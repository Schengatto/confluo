FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY appservice.py matrix_api.py store.py ./
COPY connectors ./connectors
RUN useradd --system --uid 1000 bridge && mkdir /data && chown bridge /data
USER bridge
EXPOSE 29340
CMD ["python", "-u", "appservice.py"]
