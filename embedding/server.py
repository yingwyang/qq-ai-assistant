"""qq-ai-assistant local embedding sidecar.

Loads a local Sentence-Transformers model and exposes an OpenAI-compatible
POST /v1/embeddings endpoint. Run on 127.0.0.1 only; never expose publicly.

Environment:
  KB_MODEL_PATH  model directory (default: ./models/bge-small-zh-v1.5)
  KB_DEVICE      cpu / cuda (default: cpu)
  KB_PORT        listen port (default: 8099)
"""

import os
from typing import List, Optional, Union

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel
from sentence_transformers import SentenceTransformer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
MODEL_PATH = os.environ.get(
    "KB_MODEL_PATH", os.path.join(BASE_DIR, "models", "bge-small-zh-v1.5")
)
DEVICE = os.environ.get("KB_DEVICE", "cpu")

app = FastAPI(title="qqai-kb-embed", version="1.0.0")
_model: Optional[SentenceTransformer] = None
_model_error: Optional[str] = None


def get_model() -> SentenceTransformer:
    global _model, _model_error
    if _model is None:
        if not os.path.isdir(MODEL_PATH) or not os.path.exists(os.path.join(MODEL_PATH, "config.json")):
            _model_error = f"model directory not found or incomplete: {MODEL_PATH}"
            raise RuntimeError(_model_error)
        _model = SentenceTransformer(MODEL_PATH, device=DEVICE)
        _model.max_seq_length = 512
        _model_error = None
    return _model


class EmbeddingRequest(BaseModel):
    input: Union[str, List[str]]
    model: Optional[str] = None
    normalize: bool = True


@app.get("/health")
def health():
    ready = _model is not None
    dim = None
    try:
        if _model is not None:
            dim = _model.get_sentence_embedding_dimension()
    except Exception:
        dim = None
    return {
        "status": "ok" if ready else "not_loaded",
        "modelPath": MODEL_PATH,
        "dim": dim,
        "device": DEVICE,
        "error": _model_error,
    }


@app.post("/v1/embeddings")
def embeddings(req: EmbeddingRequest):
    texts = [req.input] if isinstance(req.input, str) else list(req.input)
    if not texts:
        raise HTTPException(status_code=400, detail="input must not be empty")
    if len(texts) > 64:
        raise HTTPException(status_code=400, detail="at most 64 texts per request")
    try:
        model = get_model()
    except RuntimeError as exc:
        raise HTTPException(status_code=503, detail=str(exc))
    vectors = model.encode(
        texts, normalize_embeddings=req.normalize, show_progress_bar=False
    )
    data = [
        {"object": "embedding", "index": i, "embedding": [float(x) for x in vec]}
        for i, vec in enumerate(vectors)
    ]
    return {
        "object": "list",
        "data": data,
        "model": req.model or os.path.basename(MODEL_PATH),
        "dim": len(data[0]["embedding"]) if data else 0,
    }


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="127.0.0.1", port=int(os.environ.get("KB_PORT", "8099")))
