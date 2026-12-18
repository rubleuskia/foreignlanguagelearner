"""Run Stable-ts speech inference over a JSON-lines standard I/O channel."""

import argparse
import contextlib
import json
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--model', required=True)
    parser.add_argument('--threads', type=int, required=True)
    parser.add_argument('--download-root')
    args = parser.parse_args()

    with contextlib.redirect_stdout(sys.stderr):
        import stable_whisper
        import torch

        torch.set_num_threads(args.threads)
        model = stable_whisper.load_model(args.model, device='cpu', download_root=args.download_root)

    print(json.dumps({'producer': 'stable_whisper ' + stable_whisper.__version__,
                      'torch_version': torch.__version__}), flush=True)
    for line in sys.stdin:
        request = json.loads(line)
        try:
            with contextlib.redirect_stdout(sys.stderr):
                result = model.transcribe(request['path'], language=request['language'],
                                          fp16=False, verbose=False).to_dict()
            response = json.dumps({'result': result}, ensure_ascii=False, allow_nan=False)
        except (OSError, ValueError, RuntimeError) as error:
            response = json.dumps({'error': f'{type(error).__name__}: {error}'})
        print(response, flush=True)


if __name__ == '__main__':
    main()
