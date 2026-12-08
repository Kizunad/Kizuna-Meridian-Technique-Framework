"""用真 proto 校验目录：拿 Gradle 缓存里的 protoc 和 protobuf-java 自带的公用 .proto，把某棵 Framework 树的
technique.proto 编成描述符，再用 text_format 解析目录。目录里出现那棵树没有的字段就报错。

    python3 catalog_schema.py <目录.txtpb> [--technique ~/Code/Kizuna-Meridian-Technique-Framework] [--mod ~/Code/Kizuna-Meridian-Mod-Framework]

找不到 protoc 或 Python protobuf 时 available() 为假，调用方自己决定跳过还是报错。
"""
import argparse
import stat
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

HOME = Path.home()
TECHNIQUE = HOME / "Code/Kizuna-Meridian-Technique-Framework"
MOD = HOME / "Code/Kizuna-Meridian-Mod-Framework"
PROTO = "shared/src/main/proto"
CATALOG = "kizuna.meridian.technique.v1.TechniqueCatalog"


def _newest(pattern):
    found = sorted((HOME / ".gradle/caches/modules-2/files-2.1").glob(pattern),
                   key=lambda p: [int(x) if x.isdigit() else x for x in p.parent.parent.name.split(".")])
    return found[-1] if found else None


def available():
    try:
        import google.protobuf  # noqa: F401
    except ImportError:
        return False
    return bool(_newest("com.google.protobuf/protoc/*/*/protoc-*-linux-x86_64.exe")
                and _newest("com.google.protobuf/protobuf-java/*/*/protobuf-java-*[0-9].jar"))


def message_class(technique=TECHNIQUE, mod=MOD, work=None):
    from google.protobuf import descriptor_pb2, message_factory
    work = Path(work or tempfile.mkdtemp(prefix="catalog-schema-"))
    work.mkdir(parents=True, exist_ok=True)
    protoc = work / "protoc"
    if not protoc.exists():
        protoc.write_bytes(_newest("com.google.protobuf/protoc/*/*/protoc-*-linux-x86_64.exe").read_bytes())
        protoc.chmod(protoc.stat().st_mode | stat.S_IEXEC)
    wkt = work / "wkt"
    if not wkt.exists():
        with zipfile.ZipFile(_newest("com.google.protobuf/protobuf-java/*/*/protobuf-java-*[0-9].jar")) as jar:
            jar.extractall(wkt, [n for n in jar.namelist() if n.startswith("google/protobuf/") and n.endswith(".proto")])
    out = work / "catalog.desc"
    subprocess.run([str(protoc), f"-I{wkt}", f"-I{Path(mod) / PROTO}", f"-I{Path(technique) / PROTO}",
                    "--include_imports", f"--descriptor_set_out={out}",
                    "kizuna/meridian/technique/v1/technique.proto"], check=True, capture_output=True, text=True)
    files = descriptor_pb2.FileDescriptorSet()
    files.ParseFromString(out.read_bytes())
    return message_factory.GetMessages(list(files.file))[CATALOG]


def parse_error(text, cls):
    """能解析返回 None，否则返回第一条错误。"""
    from google.protobuf import text_format
    try:
        text_format.Parse(text, cls())
        return None
    except text_format.ParseError as error:
        return str(error)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("catalogs", nargs="+", type=Path)
    parser.add_argument("--technique", type=Path, default=TECHNIQUE)
    parser.add_argument("--mod", type=Path, default=MOD)
    args = parser.parse_args()
    if not available():
        sys.exit("找不到 protoc 或 Python protobuf，没法校验")
    cls = message_class(args.technique, args.mod)
    bad = 0
    for path in args.catalogs:
        error = parse_error(path.read_text(encoding="utf-8"), cls)
        print(f"{path}：{'过' if error is None else error}")
        bad += error is not None
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
