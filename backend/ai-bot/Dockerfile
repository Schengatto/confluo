FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY bot.py providers.py ./
RUN useradd --system --uid 1000 bot && mkdir /data && chown bot /data
USER bot
CMD ["python", "-u", "bot.py"]
