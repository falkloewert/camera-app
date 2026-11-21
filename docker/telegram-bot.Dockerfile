FROM python:3.12-alpine

ENV PYTHONUNBUFFERED=1

RUN mkdir -p /app /state && chmod 0777 /state

COPY scripts/telegram-bot.py /app/telegram-bot.py

USER 1000:1000
WORKDIR /app

ENTRYPOINT ["python3", "/app/telegram-bot.py"]
