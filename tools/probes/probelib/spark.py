"""采集独立服务端的 Spark 样本、Tick 统计和热点。"""
from contextlib import contextmanager
from pathlib import Path
import re
import subprocess

from .autojs import ProbeError
from .execution import write_json
from .verdicts import wait_for


HOTSPOTS = (
    'LootProbabilitySimulation', 'LootProgram', 'ArchaeologyJournalServerCatalog',
    'CatalogGeneration', 'CatalogStreamCodec', 'JournalTransferOutbox',
)


def profile_files(runtime):
    return set((runtime.directory / 'server/config/spark').rglob('*.sparkprofile'))


def stop_profile(runtime, before):
    runtime.console.command('spark profiler stop --save-to-file')
    runtime.console.wait(lambda line, _: 'Data has been written to:' in line or None,
                         timeout=45, description='等待 Spark 保存样本')
    files = wait_for(lambda: profile_files(runtime) - before, bool, timeout=15)
    if len(files) != 1:
        raise ProbeError(f'Spark 本次采样文件有歧义: {sorted(files)}')
    return files.pop()


def read_tps(runtime):
    runtime.console.command('spark tps')
    lines = []

    def summary(line, _):
        body = re.search(r'\[spark-worker-pool-[^\]]+\]\s*(?:\[[^\]]+\])?:\s*(.*)', line)
        if body and (lines or 'TPS from last' in body[1]):
            text = body[1].strip()
            if text and text != '[⚡]':
                lines.append(text)
            if '(process)' in text or len(lines) >= 7:
                return lines
        return None

    return runtime.console.wait(summary, timeout=25, description='取得 Spark TPS 和 MSPT')


def summarize(runtime, spark_jar: Path, profile: Path, output: Path):
    thread = 'Server thread'
    source = Path(__file__).with_name('SparkProfileSummary.java')
    java = runtime.config.get('java') or runtime.launch['java']
    with output.open('w', encoding='utf-8', newline='\n') as stream:
        subprocess.run([java, '-cp', str(spark_jar), str(source), str(profile), thread, *HOTSPOTS],
                       stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=60)
    if f'{thread} samples=' not in output.read_text(encoding='utf-8'):
        raise ProbeError(f'Spark 样本缺少目标线程 {thread}: {output}')


@contextmanager
def profile_rounds(runtime, spark_jar: Path | None):
    if spark_jar is None:
        yield
        return

    before = profile_files(runtime)
    runtime.console.command('spark profiler start --save-to-file')
    runtime.console.wait(lambda line, _: 'profiler is now running' in line.lower() or None,
                         timeout=30, description='启动 Spark profiler')
    try:
        yield
    except BaseException:
        # 采样失败时仍结束剖析，收尾错误不能覆盖负载的首发异常。
        try:
            stop_profile(runtime, before)
        except Exception as error:
            runtime.cleanup_errors.append(f'Spark 收尾: {type(error).__name__}: {error}')
        raise

    profile = stop_profile(runtime, before)
    metrics = read_tps(runtime)
    summary = runtime.directory / 'spark-summary.txt'
    evidence = {'profile': str(profile), 'summary': str(summary), 'tpsMspt': metrics}
    write_json(runtime.directory / 'spark-metrics.json', evidence)
    summarize(runtime, spark_jar, profile, summary)
