import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import struct
import numpy as np
from coremltools.libmilstoragepython import (
    _BlobStorageWriter as Writer,
    _BlobStorageReader as Reader,
)
from coremltools.proto import Model_pb2 as proto

parser = argparse.ArgumentParser(
    description="Build X7's 128-token benchmark for the pinned Qwen3.5-4B Core ML export."
)
parser.add_argument("source", type=Path)
parser.add_argument("dest", type=Path)
args = parser.parse_args()
source = args.source.resolve(strict=True)
dest = args.dest.resolve()
if not source.is_dir() or dest.exists() or source in dest.parents:
    parser.error("Use a new output directory outside the source tree.")
if not __debug__:
    parser.error("Layout checks must be enabled.")
dest.mkdir(parents=True)
manifest = json.loads(
    (Path(__file__).resolve().parents[2] / "ios" / "QwenManifest.json").read_text()
)


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(2**22), b""):
            h.update(chunk)
    return h.hexdigest()


def verify(path):
    if digest(path) != manifest[str(path.relative_to(source))]:
        raise ValueError(path)


refs = re.compile(
    r'tensor<(int8|fp16), \[([\d, ]+)\]>\(BLOBFILE\(path = string\("@model_path/weights/weight.bin"\), offset = uint64\((\d+)\)\)\)'
)


def ref(kind, shape, off):
    return f'tensor<{kind}, [{shape}]>(BLOBFILE(path = string("@model_path/weights/weight.bin"), offset = uint64({off})))'


def convert(name):
    src = source / (name + ".mlmodelc")
    out = dest / src.name
    (out / "weights").mkdir(exist_ok=True, parents=True)
    (out / "analytics").mkdir(exist_ok=True)
    for f in [
        "coremldata.bin",
        "analytics/coremldata.bin",
        "weights/weight.bin",
        "model.mil",
    ]:
        verify(src / f)
        if f.endswith("coremldata.bin"):
            shutil.copyfile(src / f, out / f)
    read = Reader(str(src / "weights/weight.bin"))
    writer = Writer(str(out / "weights/weight.bin"))
    cache = {}

    def transform(line):
        found = refs.findall(line)
        if not found:
            return line
        if (
            len(found) == 2
            and found[0][0] == "int8"
            and "constexpr_blockwise_shift_scale(" in line
        ):
            a, b = found
            rows, cols = map(int, a[1].split(", "))
            if cols % 32 == 0 and rows >= 512 and b[1] == f"{rows}, 1":
                if a not in cache:
                    w = read.read_int8_data(int(a[2])).reshape(-1, cols)
                    old = (
                        read.read_fp16_data(int(b[2])).view(np.float16).reshape(rows, 1)
                    )
                    scale = np.empty(w.shape[0], np.float32)
                    q = np.empty_like(w)
                    for i in range(0, len(q), 65536):
                        v = w[i : i + 65536].astype(np.float32)
                        s = np.maximum(v.max(axis=1) / 7, -v.min(axis=1) / 8)
                        s = np.maximum(s, 1 / 8)
                        q[i : i + len(v)] = np.clip(
                            np.rint(v / s[:, None]), -8, 7
                        ).astype(np.int8)
                        scale[i : i + len(v)] = s
                    f = (scale.reshape(rows, -1) * old).astype(np.float16).ravel()
                    if not np.all(np.isfinite(f)):
                        raise ValueError(name)
                    cache[a] = ref("int4", a[1], writer.write_int4_data(q.ravel()))
                    cache[b] = ref(
                        "fp16", f"{rows}, 1", writer.write_fp16_data(f.view(np.uint16))
                    )

        def rewrite(m):
            key = m.groups()
            if key not in cache:
                kind, shape, offset = key
                x = getattr(read, "read_" + kind + "_data")(int(offset))
                cache[key] = ref(
                    kind, shape, getattr(writer, "write_" + kind + "_data")(x)
                )
            return cache[key]

        return refs.sub(rewrite, line)

    lines = (src / "model.mil").read_text().splitlines(True)
    assert sum(len(refs.findall(line)) for line in lines) == sum(
        line.count("BLOBFILE") for line in lines
    )
    mil = "".join(map(transform, lines))
    assert "tensor<int4," in mil
    (out / "model.mil").write_text(mil)


for name in ["part" + str(i) for i in range(9)] + ["head"]:
    convert(name)
    print(name, flush=True)
for k in ("embedding.bin", "embedding.scales", "model.json"):
    verify(source / k)
    shutil.copyfile(source / k, dest / k)

# This Core ML container layout is specific to the SHA-256 verified source above.
for i in range(1, 9):
    prefix = f"part{i}.mlmodelc/"
    name = prefix + "coremldata.bin"
    data = (dest / name).read_bytes()
    n = struct.unpack_from("<Q", data, 75)[0]
    assert len(data) == 83 + n + 32
    spec = proto.ModelDescription.FromString(data[83 : 83 + n])
    assert [x.name for x in spec.functions] == ["step", "step_long"]
    del spec.functions[1:]
    f = spec.functions[0]
    for inp in f.input:
        if inp.name == "mask":
            assert inp.type.multiArrayType.shape[-1] == 16384
            inp.type.multiArrayType.shape[-1] = 128
    assert len(f.state) == 2
    for s in f.state:
        shape = s.type.stateType.arrayType.shape
        shape[3 if s.name == "keys0" else 2] = 128
    buf = spec.SerializeToString()
    (dest / name).write_bytes(
        data[:75] + struct.pack("<Q", len(buf)) + buf + data[n + 83 :]
    )
    name = prefix + "model.mil"
    mil = (dest / name).read_text().split("    func step_long<", 1)[0] + "}\n"
    mil = re.sub(r"(?<=[ ,])16384(?=[,\]])", "128", mil)
    assert "16384]" not in mil
    (dest / name).write_text(mil)
cfg = json.loads((dest / "model.json").read_text())
cfg.update(span=128, spans=1)
(dest / "model.json").write_text(json.dumps(cfg, indent=2) + "\n")

# Keep the batched prefill graph and prune unused recurrent steps for decoding.
for i in range(8):
    prefix = f"part{i}.mlmodelc/"
    name = prefix + "coremldata.bin"
    data = (dest / name).read_bytes()
    n = struct.unpack_from("<Q", data, 75)[0]
    spec = proto.ModelDescription.FromString(data[83 : 83 + n])
    assert len(spec.functions) == 1 and spec.functions[0].name == "step"
    spec.functions.add().CopyFrom(spec.functions[0])
    spec.functions[1].name = "decode"
    buf = spec.SerializeToString()
    footer = data[n + 83 :]
    assert len(footer) in (16, 32) and footer == footer[:16] * (len(footer) // 16)
    (dest / name).write_bytes(
        data[:75] + struct.pack("<Q", len(buf)) + buf + footer[:16] * 2
    )
    name = prefix + "model.mil"
    mil = (dest / name).read_text()
    function = mil[mil.index("    func step<") : mil.rindex("}")].replace(
        "func step<", "func decode<"
    )
    state = re.findall(r"tensor<fp16, \[1, 32, 128, 128\]> (\w+) = add\(", function)
    assert len(state) == 24
    lines = function.splitlines()
    for j, line in enumerate(lines):
        if " rec_out = concat(" in line:
            lines[j] = re.sub(
                r"values = \([^)]+\)", "values = (" + ", ".join(state[::8]) + ")", line
            )
        elif " = stack(" in line and "[1, 8, 32, 128]" in line:
            first = re.search(r"values = \((\w+),", line)[1]
            lines[j] = re.sub(
                r"values = \([^)]+\)", "values = (" + ", ".join([first] * 8) + ")", line
            )
    needed = set(re.findall(r"\w+", lines[-1].split("->")[1]))
    keep = [lines[-1]]
    for line in reversed(lines[1:-1]):
        match = re.search(r"\s(\w+) = \w+\(", line)
        if not match:
            raise ValueError(line[:70])
        if match[1] in needed:
            keep.append(line)
            needed.update(
                re.findall(r"\w+", line[line.index(" = ") + 3 :].split("[name = ")[0])
            )
    single = lines[0] + "\n" + "\n".join(reversed(keep)) + "\n"
    assert (
        len(re.findall(r"tensor<fp16, \[1, 32, 128, 128\]> (\w+) = add\(", single)) == 3
    )
    (dest / name).write_text(mil[: mil.rindex("}")] + single + "}\n")


result = {k: digest(dest / k) for k in manifest}

if result != json.loads(
    (Path(__file__).resolve().parents[2] / "ios" / "Qwen4Manifest.json").read_text()
):
    raise ValueError("This build differs from the verified iPhone model")
