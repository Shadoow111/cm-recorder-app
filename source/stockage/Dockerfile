FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY cmstockage cmstockage
ENV CM_DOSSIER=/data PYTHONDONTWRITEBYTECODE=1
EXPOSE 8790
CMD ["uvicorn", "cmstockage.main:app", "--host", "0.0.0.0", "--port", "8790", "--no-server-header"]
