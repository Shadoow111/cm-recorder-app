"""Serveur facultatif de CM recorder : range des PDF, rien d'autre.

Il ne reçoit jamais d'audio, ne transcrit pas et ne rédige pas.
Rangement : DOSSIER/<matière>/<fichier>.pdf
"""
import hashlib
import hmac
import os
import re
import tempfile
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import FileResponse

RACINE = Path(os.environ.get("CM_DOSSIER", "/data"))
JETON = os.environ.get("CM_JETON", "")
TAILLE_MAX = int(os.environ.get("CM_TAILLE_MAX_MO", "50")) * 1024 * 1024
JETON_MIN = 16

MATIERE_RE = re.compile(r"[A-Za-z0-9](?:[A-Za-z0-9._-]{0,62}[A-Za-z0-9])?")
FICHIER_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,120}\.pdf")


def norme(t: str) -> str:
    """Un jeton recopié au clavier du téléphone peut gagner des espaces, tirets ou majuscules."""
    return re.sub(r"[\s_-]", "", t).lower()


if len(norme(JETON)) < JETON_MIN:
    raise SystemExit(f"CM_JETON absent ou trop court ({JETON_MIN} caractères au minimum, sans compter les tirets).")

app = FastAPI(title="CM recorder, stockage", docs_url=None, redoc_url=None, openapi_url=None)


def auth(authorization: str = Header(default="")) -> None:
    recu = norme(authorization.removeprefix("Bearer "))
    if not hmac.compare_digest(recu.encode(), norme(JETON).encode()):
        raise HTTPException(401, "jeton invalide")


def chemin(matiere: str, nom: str) -> Path:
    if not MATIERE_RE.fullmatch(matiere) or ".." in matiere:
        raise HTTPException(400, "nom de matière invalide")
    if not FICHIER_RE.fullmatch(nom) or ".." in nom:
        raise HTTPException(400, "nom de fichier invalide")
    p = RACINE / matiere / nom
    if not p.resolve().is_relative_to(RACINE.resolve()):   # lien symbolique qui sortirait du dossier
        raise HTTPException(400, "chemin invalide")
    return p


def fiche(p: Path) -> dict:
    s = p.stat()
    return {"module": p.parent.name, "name": p.name, "size": s.st_size, "mtime": int(s.st_mtime * 1000)}


@app.get("/api/health")
def sante():
    return {"ok": True}


@app.get("/api/check", dependencies=[Depends(auth)])
def verifier():
    ecriture = RACINE.is_dir() and os.access(RACINE, os.W_OK)
    return {"ok": ecriture, "service": "cm-recorder-stockage", "max_size": TAILLE_MAX, "writable": ecriture}


@app.get("/api/pdfs", dependencies=[Depends(auth)])
def lister(module: str | None = None):
    if module is not None and not MATIERE_RE.fullmatch(module):
        raise HTTPException(400, "nom de matière invalide")
    dossiers = [RACINE / module] if module else (sorted(RACINE.iterdir()) if RACINE.is_dir() else [])
    return [fiche(p) for d in dossiers if d.is_dir() and MATIERE_RE.fullmatch(d.name)
            for p in sorted(d.glob("*.pdf")) if p.is_file() and FICHIER_RE.fullmatch(p.name)]


@app.put("/api/pdfs/{matiere}/{nom}", dependencies=[Depends(auth)])
async def envoyer(matiere: str, nom: str, request: Request):
    p = chemin(matiere, nom)
    annonce = request.headers.get("content-length", "")
    if annonce.isdigit() and int(annonce) > TAILLE_MAX:
        raise HTTPException(413, "fichier trop lourd")
    p.parent.mkdir(parents=True, exist_ok=True)
    # écriture à côté puis renommage : jamais de PDF à moitié écrit
    fd, tmp = tempfile.mkstemp(prefix=".envoi-", dir=p.parent)
    try:
        h, taille, debut, fin = hashlib.sha256(), 0, b"", b""
        with os.fdopen(fd, "wb") as f:
            async for bloc in request.stream():
                taille += len(bloc)
                if taille > TAILLE_MAX:
                    raise HTTPException(413, "fichier trop lourd")
                if len(debut) < 5:
                    debut = (debut + bloc)[:5]
                fin = (fin + bloc)[-1024:]
                h.update(bloc)
                f.write(bloc)
            f.flush()
            await run_in_threadpool(os.fsync, f.fileno())
        if not debut.startswith(b"%PDF-") or b"%%EOF" not in fin:
            raise HTTPException(415, "ce fichier n'est pas un PDF complet")
        os.chmod(tmp, 0o644)
        os.replace(tmp, p)
    finally:
        Path(tmp).unlink(missing_ok=True)
    return {**fiche(p), "sha256": h.hexdigest()}


@app.get("/api/pdfs/{matiere}/{nom}", dependencies=[Depends(auth)])
def telecharger(matiere: str, nom: str):
    p = chemin(matiere, nom)
    if not p.is_file():
        raise HTTPException(404, "PDF introuvable")
    return FileResponse(p, media_type="application/pdf", filename=nom)


@app.delete("/api/pdfs/{matiere}/{nom}", dependencies=[Depends(auth)])
def supprimer(matiere: str, nom: str):
    p = chemin(matiere, nom)
    if not p.is_file():
        raise HTTPException(404, "PDF introuvable")
    p.unlink()
    return {"ok": True}
