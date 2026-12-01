"""核对已授权的脚本探针所依赖的仓内 Java 声明。"""
from checkslib.checks import run
from checkslib.probe_contracts import check


if __name__ == '__main__':
    raise SystemExit(run(check, __doc__))
