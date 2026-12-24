import os
import tempfile
from pathlib import Path

RACINE = tempfile.mkdtemp()
os.environ.update(CM_DOSSIER=RACINE, CM_JETON="Jeton-De-Test-1234567890", CM_TAILLE_MAX_MO="1")

from fastapi.testclient import TestClient  # noqa: E402

from cmstockage.main import app  # noqa: E402

c = TestClient(app, headers={"Authorization": "Bearer Jeton-De-Test-1234567890"})
PDF = b"%PDF-1.4\n" + b"x" * 500 + b"\n%%EOF\n"


def test_jeton_obligatoire():
    for h in ({"Authorization": ""}, {"Authorization": "Bearer faux"}, {"Authorization": "Bearer é"}):
        for m, u in (("GET", "/api/check"), ("GET", "/api/pdfs"), ("PUT", "/api/pdfs/a/b.pdf"),
                     ("GET", "/api/pdfs/a/b.pdf"), ("DELETE", "/api/pdfs/a/b.pdf")):
            r = c.request(m, u, headers={k: v.encode() for k, v in h.items()})
            assert r.status_code == 401, (m, u)


def test_cycle():
    assert c.get("/api/check").json()["ok"]
    r = c.put("/api/pdfs/R1.01/R101_2026-12-15.pdf", content=PDF)
    assert r.status_code == 200 and r.json()["size"] == len(PDF)
    assert [x["name"] for x in c.get("/api/pdfs").json()] == ["R101_2026-12-15.pdf"]
    assert c.get("/api/pdfs", params={"module": "R1.01"}).json()[0]["module"] == "R1.01"
    assert c.get("/api/pdfs/R1.01/R101_2026-12-15.pdf").content == PDF
    assert c.put("/api/pdfs/R1.01/R101_2026-12-15.pdf", content=PDF + b"\n").status_code == 200
    assert len(c.get("/api/pdfs").json()) == 1
    assert c.delete("/api/pdfs/R1.01/R101_2026-12-15.pdf").status_code == 200
    assert c.get("/api/pdfs/R1.01/R101_2026-12-15.pdf").status_code == 404


def test_refus():
    assert c.put("/api/pdfs/a/b.pdf", content=b"bonjour").status_code == 415
    assert c.put("/api/pdfs/a/b.pdf", content=PDF[:-10]).status_code == 415       # tronqué
    assert c.put("/api/pdfs/a/b.pdf", content=b"%PDF-" + b"0" * 1048576).status_code == 413
    flux = (b"0" * 65536 for _ in range(40))                                        # sans Content-Length
    assert c.put("/api/pdfs/a/b.pdf", content=flux).status_code == 413
    for u in ("/api/pdfs/a/b.txt", "/api/pdfs/a/.b.pdf", "/api/pdfs/a../b.pdf",
              "/api/pdfs/..%2f..%2fetc/b.pdf", "/api/pdfs/%2e%2e/b.pdf", "/api/pdfs/a/%2e%2e%2fb.pdf"):
        assert c.put(u, content=PDF).status_code in (400, 404, 405), u
    assert [p for p in Path(RACINE).rglob("*") if p.is_file()] == []


def test_lien_symbolique():
    dehors = tempfile.mkdtemp()
    os.symlink(dehors, Path(RACINE) / "lien")
    assert c.put("/api/pdfs/lien/b.pdf", content=PDF).status_code == 400
    (Path(RACINE) / "lien").unlink()
