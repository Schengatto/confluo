FROM python:3.13-slim
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app.py ./
RUN useradd --system --uid 1000 stt && mkdir /data && chown stt /data
USER stt
EXPOSE 8092
CMD ["python", "-u", "app.py"]
