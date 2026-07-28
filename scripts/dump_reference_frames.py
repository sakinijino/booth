"""Dump reference protocol frames as hex, for Rust wire-compat golden tests.

Run from repo root:
    uv run --with "protobuf>=6.31" python scripts/dump_reference_frames.py

Builds the exact same requests as src/volcano_client.py (StartSession /
TaskRequest / FinishSession) with fixed inputs and prints hex. The Rust
crate embeds this output in crates/booth-core/src/frames.rs tests.
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

# isort: off
from src.python_protogen.common import rpcmeta_pb2  # noqa: F401
from src.python_protogen.common.events_pb2 import Type
from src.python_protogen.products.understanding.base import au_base_pb2  # noqa: F401
from src.python_protogen.products.understanding.ast.ast_service_pb2 import (
    TranslateRequest,
)
# isort: on

SESSION_ID = "golden-session-id"


def base_request(event: int) -> TranslateRequest:
    request = TranslateRequest()
    request.request_meta.SessionID = SESSION_ID
    request.event = event
    request.user.uid = "booth_client"
    request.user.did = "booth_client"
    return request


def with_audio(request: TranslateRequest, data: bytes = b"") -> TranslateRequest:
    request.source_audio.format = "wav"
    request.source_audio.rate = 16000
    request.source_audio.bits = 16
    request.source_audio.channel = 1
    if data:
        request.source_audio.binary_data = data
    request.target_audio.format = "ogg_opus"
    request.target_audio.rate = 24000
    return request


start = with_audio(base_request(Type.StartSession))
start.request.mode = "s2s"
start.request.source_language = "en"
start.request.target_language = "zh"

task = with_audio(base_request(Type.TaskRequest), bytes([1, 2, 3, 4]))

finish = base_request(Type.FinishSession)

print("start_session =", start.SerializeToString().hex())
print("task_request  =", task.SerializeToString().hex())
print("finish        =", finish.SerializeToString().hex())
