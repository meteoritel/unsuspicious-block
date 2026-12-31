"""运行 NeoForge 回归、素材、专项巡检和性能探针。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import sys
import time
import traceback
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from toolslib.cli import configure_console
from toolslib.repo import repo_root
from probelib.autojs import ProbeError, active_case
from probelib.cases import Case
from probelib.environment import (
    DEFAULT_CONFIG_PATH,
    add_session_arguments,
    apply_cli_overrides,
    example_config_dict,
    load_environment,
)
from probelib.metrics import Metrics
from probelib.preparation import PreparationBatch, gradle
from probelib.execution import finalize_run, write_json
from probelib.runtime import Runtime, digest, read_artifact, validate_mod_jar
from probelib.workspace import resolve_run_directory


def case_record(spec, *, status='error', **fields):
    return dict(name=spec.id, surface=spec.surface, status=status, assertions=[], screenshots=[], duration=0,
                requiredChecks=[check.id for check in spec.required],
                **fields)


def _checkpoint(directory, snapshot, case):
    try:
        write_json(directory / 'probe-run.json', snapshot)
    except (OSError, ValueError, TypeError) as error:
        case.setdefault('evidenceGaps', []).append(f'{snapshot["phase"]} 保存用例现场失败: {error}')


def run_case(spec, runtime, run_record):
    record = case_record(spec, session=runtime.directory.name, language=runtime.needs.language, phase='case')
    started = time.monotonic()
    probe = Case(runtime, record, spec.required)
    run_record['cases'].append(record)
    token = active_case.set(record)
    try:
        spec.execute(probe)
        probe.verdict.complete()
        if spec.surface == 'gui' and not any(not shot.get('diagnostic') for shot in record['screenshots']):
            raise ProbeError('GUI 用例缺少实际 PNG')
        record['status'] = 'pass'
    except AssertionError as error:
        record.update(status='fail', message=str(error))
    except Exception as error:
        record.update(status='error', message=str(error), traceback=traceback.format_exc())
    except (KeyboardInterrupt, SystemExit) as error:
        record.update(status='error', interrupted=True, message=type(error).__name__)
        raise
    finally:
        record['checks'] = list(probe.verdict.results.values())
        try:
            if record['status'] != 'pass' and not record.get('interrupted'):
                probe.diagnostic_screenshot()
            checkpoint = dict(run_record, phase='before-cleanup')
            _checkpoint(runtime.directory.parent, checkpoint, record)
        finally:
            try:
                probe.cleanup()
            except (KeyboardInterrupt, SystemExit) as error:
                record.setdefault('cleanupErrors', []).append(f'用例清理中断: {type(error).__name__}')
                raise
            finally:
                active_case.reset(token)
        if errors := record.get('cleanupErrors'):
            record.update(primaryStatus=record['status'], primaryFailure=record.get('message', ''),
                          status='error', message='清理失败: ' + '; '.join(errors))
        record['duration'] = round(time.monotonic() - started, 3)
    return record


def execute_plan(root, directory, plan, config, arguments, record, recipe_cards, metrics):
    from probelib.selection import CASES

    batch = PreparationBatch(directory / 'prepared') if len(plan) > 1 else None
    artifact = arguments.artifact
    if artifact is None:
        record['phase'] = 'build'
        with metrics.measure('gradle.host'):
            metrics.gradle_calls += 1
            gradle(root, ['build', 'writeProbeArtifact'], directory / 'build.log')
        artifact = root / 'build/probes/artifact.json'
    release_hash = digest(Path(read_artifact(artifact)['jar']))
    record['buildHash'] = release_hash
    for index, session_plan in enumerate(plan, start=1):
        needs, names = session_plan.needs, session_plan.cases
        session_dir = directory / f'{index:02d}'
        session_dir.mkdir()
        session = dict(name=session_dir.name, **session_plan.describe())
        record['sessions'].append(session)
        session_config = config | {'background': False} if CASES[names[0]].manual else config
        runtime = Runtime(root, session_dir, session_config, needs, batch=batch,
                          recipe_cards=recipe_cards if needs.recipe_cards else None,
                          compatibility_jar=arguments.recipe_card_mekanism if needs.recipe_cards else None)
        try:
            record['phase'] = 'prepare'
            runtime.prepare(artifact)
            if runtime.manifest['dependencies'][0]['sha256'] != release_hash:
                raise ProbeError('宿主发布物在会话之间发生变化')
            record['phase'] = 'launch'
            runtime.start('server')
            record['phase'] = 'cases'
            for name in names:
                with runtime.metrics.measure('case.' + name):
                    result = run_case(CASES[name], runtime, record)
                _checkpoint(directory, record, result)
                print(f'{name} [{needs.language}] 仅机械检查（尚未实机验收）: {result["status"]}', flush=True)
                if result['status'] == 'error':
                    return
                runtime.require_live_processes()
        finally:
            try:
                with ExitStack() as logs:
                    try:
                        logs.enter_context(runtime.capture_logs(session, 'tailLogs'))
                    finally:
                        runtime.close()
            finally:
                session['cleanupErrors'] = runtime.cleanup_errors
                record['cleanupErrors'].extend(f'{session_dir.name}: {message}' for message in runtime.cleanup_errors)
                session['manifest'] = f'{session_dir.name}/manifest.json' if runtime.manifest else None
                session['metrics'] = runtime.metrics.summary()
                metrics.include(runtime.metrics)
        if runtime.cleanup_errors:
            return


def run_env_command(argv):
    parser = argparse.ArgumentParser(prog='run.py env', description='查看或初始化探针本地环境配置')
    parser.add_argument('--config', type=Path, help='本地依赖配置，默认 .local/probes.json')
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument('--show', action='store_true', help='显示当前配置生效值与来源')
    action.add_argument('--init', action='store_true', help='按统一模板生成本地探针配置')
    parser.add_argument('--force', action='store_true', help='配合 --init 覆盖已存在的配置文件')
    args = parser.parse_args(argv)
    root = repo_root()
    config_path = args.config or (root / DEFAULT_CONFIG_PATH)
    if args.init:
        if config_path.exists() and not args.force:
            print(f'配置已存在（传入 --force 可覆盖）: {config_path}', file=sys.stderr)
            return 2
        write_json(config_path, example_config_dict())
        print(f'已生成探针配置模板: {config_path}')
        return 0
    if not config_path.is_file():
        print(f'配置文件不存在: {config_path}（可运行 python tools/probes/run.py env --init 创建）', file=sys.stderr)
        return 2
    try:
        config, sources = load_environment(config_path, (), require_eula=False, bind_ports=False)
    except (ProbeError, OSError, ValueError) as error:
        print(f'[env] {error}', file=sys.stderr)
        return 2
    entries = {key: {'value': config[key], 'source': sources[key]} for key in config}
    print(json.dumps(dict(configPath=str(config_path), entries=entries), ensure_ascii=False, indent=2))
    return 0


def main(argv=None):
    configure_console()
    argv = sys.argv[1:] if argv is None else argv
    match argv[:1]:
        case ['env']:
            return run_env_command(argv[1:])
        case ['loot-injection']:
            from loot_injection import run
            return run.main(argv[1:])
        case ['benchmark']:
            from probelib import benchmark
            return benchmark.main(argv[1:])
        case ['inspect-tooltips']:
            from probelib import inspect_tooltips
            return inspect_tooltips.main(argv[1:])
    try:
        from probelib.selection import CASES, SUITES, describe_case, sessions
    except ProbeError as error:
        print(f'[probe.catalog] {error}', file=sys.stderr)
        return 2
    if argv[:1] == ['new']:
        from probelib.authoring import create
        return create(argv[1:])
    if argv and argv[0] in ('describe', 'lint'):
        parser = argparse.ArgumentParser(prog=f'run.py {argv[0]}')
        parser.add_argument('id', choices=CASES)
        name = parser.parse_args(argv[1:]).id
        if argv[0] == 'describe':
            print(json.dumps(describe_case(name), ensure_ascii=False, indent=2))
            return 0
        from checks.checkslib.checks import execute
        from checks.checkslib.probe_contracts import check_case
        return execute(lambda: check_case(CASES[name]))

    preview = argv[:1] == ['plan']
    if preview:
        argv = argv[1:]
    parser = argparse.ArgumentParser(description=__doc__, epilog=(
        '离线编写命令 new、describe、lint、plan。'
        '专项命令：env（环境配置）、loot-injection（战利品数据流）、benchmark（性能基准）、inspect-tooltips（Tooltip 巡检）。'
        '运行 run.py <专项命令> --help 查看参数。'
    ))
    add_session_arguments(parser, include_heap=True)
    selection = parser.add_mutually_exclusive_group(required=True)
    selection.add_argument('--list', action='store_true', help='列出用例、套件和启动需求')
    selection.add_argument('--only', action='append', choices=CASES,
                           help='精确选例，可重复；按首次出现去重，同组保序，跨组按启动键串行')
    selection.add_argument('--suite', choices=SUITES, help='按任务选跑；assets 为 Wiki 截图与配方素材')
    parser.add_argument('--language', choices=('en_us', 'zh_cn'), action='append',
                        help='素材客户端语言，可重复，每种语言使用独立会话')
    parser.add_argument('--recipe-card-namespace', action='append',
                        help='配方卡片分支的命名空间，可重复，默认 unsuspiciousblock；使用 * 表示全部')
    parser.add_argument('--recipe-card-category', action='append',
                        help='配方卡片分支的 JEI 分类 ID，可重复')
    parser.add_argument('--recipe-card', action='append',
                        help='配方卡片分支的配方 ID，可重复')
    parser.add_argument('--recipe-card-scale', type=int, default=3,
                        help='配方卡片分支的整数倍率，默认 3')
    parser.add_argument('--recipe-card-variant', type=int, default=0,
                        help='配方卡片分支的候选序号，默认 0')
    parser.add_argument('--recipe-card-sealing-previews', action='store_true',
                        help='包含经实际合成校验的 Wiki 封装配方示例')
    parser.add_argument('--recipe-card-mekanism', type=Path, help='配方联动使用的 Mekanism NeoForge JAR')
    parser.add_argument('--validate', action='store_true', help='只校验输入，不构建或启动')
    arguments = parser.parse_args(argv)
    if arguments.list:
        print(json.dumps([describe_case(name) for name in CASES], ensure_ascii=False, indent=2))
        return 0
    root = repo_root()
    source = 'explicit' if arguments.only else arguments.suite
    selected = list(dict.fromkeys(arguments.only)) if arguments.only else list(SUITES[source])
    if arguments.background and any(CASES[name].manual and 'client' in CASES[name].needs.sides for name in selected):
        parser.error('手动截图用例需要可见游戏窗口')
    if arguments.language and not any(CASES[name].asset for name in selected):
        parser.error('--language 适用于截图和配方素材用例')
    languages = tuple(dict.fromkeys(arguments.language)) if arguments.language else ('en_us',)
    if arguments.suite == 'assets' and not arguments.language:
        languages = ('en_us', 'zh_cn')
    plan = sessions(selected, languages)
    planned_cases = [(session.needs, name) for session in plan for name in session.cases]
    recipe_card_selected = any(session.needs.recipe_cards for session in plan)
    recipe_card_arguments = (arguments.recipe_card_namespace is not None
                             or arguments.recipe_card_category is not None
                             or arguments.recipe_card is not None
                             or arguments.recipe_card_sealing_previews
                             or arguments.recipe_card_mekanism is not None
                             or arguments.recipe_card_scale != 3
                             or arguments.recipe_card_variant != 0)
    if recipe_card_arguments and not recipe_card_selected:
        parser.error('配方卡片参数仅适用于 recipe-card-export 分支')
    if not 1 <= arguments.recipe_card_scale <= 6:
        parser.error('--recipe-card-scale 需要 1..6')
    if arguments.recipe_card_variant < 0:
        parser.error('--recipe-card-variant 需要非负整数')
    if any(value == '' for values in (arguments.recipe_card_namespace, arguments.recipe_card_category,
                                      arguments.recipe_card) if values for value in values):
        parser.error('配方卡片筛选值不能为空')
    recipe_cards = None
    if recipe_card_selected:
        recipe_cards = dict(namespaces=arguments.recipe_card_namespace or ['unsuspiciousblock'],
                            categories=arguments.recipe_card_category or [],
                            recipes=arguments.recipe_card or [], scale=arguments.recipe_card_scale,
                            variant=arguments.recipe_card_variant,
                            sealingPreviews=arguments.recipe_card_sealing_previews)
    if preview:
        print(json.dumps([session.describe() for session in plan], ensure_ascii=False, indent=2))
        return 0
    record = dict(selection=source, selected=selected, unselected=[name for name in CASES if name not in selected],
                  sessions=[], cases=[], phase='validate', cleanupErrors=[])
    exit_code = 0
    owns_directory = False
    metrics = Metrics()
    try:
        directory = resolve_run_directory(root, arguments.run_dir)
        sides = tuple(dict.fromkeys(side for session in plan for side in session.needs.script_sides))
        config, _ = load_environment(arguments.config or root / DEFAULT_CONFIG_PATH, sides)
        apply_cli_overrides(config, arguments)
        if arguments.artifact:
            read_artifact(arguments.artifact)
        if arguments.recipe_card_mekanism:
            arguments.recipe_card_mekanism = validate_mod_jar(arguments.recipe_card_mekanism, 'mekanism')
        if arguments.validate:
            print(json.dumps(dict(selection=source, selected=selected, sessions=[
                session.describe() for session in plan
            ]), ensure_ascii=False, indent=2))
            return 0
        directory.mkdir(parents=True)
        record['runId'] = directory.name
        owns_directory = True
        execute_plan(root, directory, plan, config, arguments, record, recipe_cards, metrics)
    except (ProbeError, OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile) as error:
        record.update(error=str(error), traceback=traceback.format_exc())
        print(f'[{record["phase"]}] {error}', file=sys.stderr)
        exit_code = 2
    except BaseException as error:
        record.update(error=f'{type(error).__name__}: {error}'.rstrip(': '), traceback=traceback.format_exc(),
                      interrupted=not isinstance(error, Exception))
        raise
    finally:
        if owns_directory:
            for needs, name in planned_cases[len(record['cases']):]:
                reason = record.get('error') or ('前序清理失败，未执行' if record['cleanupErrors'] else '前序工具错误，未执行')
                skipped = case_record(CASES[name], status='skipped', message=reason, reason=reason, executed=False)
                if CASES[name].asset:
                    skipped['language'] = needs.language
                record['cases'].append(skipped)
            record['metrics'] = metrics.summary()
            exit_code = finalize_run(directory, record)
            print(f'证据: {directory}')
    return exit_code


if __name__ == '__main__':
    raise SystemExit(main())
