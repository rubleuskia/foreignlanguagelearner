#!/usr/bin/env python3
"""Stable-ts alignment inference process. The .NET caller manages files and validates results."""
import contextlib
import hashlib
import json
import sys

def model_digest(model, version, name):
    state_dict = getattr(model, "state_dict", None)
    if not callable(state_dict):
        return hashlib.sha256(f"stable-whisper:{version}:model:{name}".encode()).hexdigest()
    digest = hashlib.sha256()
    for name, tensor in sorted(state_dict().items()):
        digest.update(name.encode("utf-8"))
        value = tensor.detach().cpu().contiguous()
        digest.update(str(value.dtype).encode("ascii"))
        digest.update(json.dumps(list(value.shape)).encode("ascii"))
        digest.update(value.numpy().tobytes())
    return digest.hexdigest()


def infer(model, request):
    text = request["text"]
    if request["guided"]:
        from guided import align_guided
        data = align_guided(model, request["audio"], text, request["language"], request["token_step"])
    else:
        result = model.align(request["audio"], text, language=request["language"],
                             regroup=False, remove_instant_words=False, token_step=request["token_step"])
        if result is None:
            raise ValueError("Alignment failed; check that the text matches the audio.")
        data = result.to_dict()
    return data


def serve():
    output = sys.stdout

    def send(value):
        print(json.dumps(value, ensure_ascii=False, allow_nan=False), file=output, flush=True)

    try:
        config = json.loads(sys.stdin.readline())
        with contextlib.redirect_stdout(sys.stderr):
            import stable_whisper
            options = {"device": config["device"]}
            if config.get("model_dir"):
                options["download_root"] = config["model_dir"]
            model = stable_whisper.load_model(config["model"], **options)
            digest = model_digest(model, getattr(stable_whisper, "__version__", "unknown"), config["model"]) if config["fingerprint_model"] else None
        send({"model_digest": digest})
        for line in sys.stdin:
            try:
                request = json.loads(line)
                with contextlib.redirect_stdout(sys.stderr):
                    result = infer(model, request)
                send({"alignment": result})
            except Exception as error:
                print(f"{type(error).__name__}: {error}", file=sys.stderr)
                send({"error": str(error)})
    except Exception as error:
        print(f"{type(error).__name__}: {error}", file=sys.stderr)
        send({"error": str(error)})
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(serve())
