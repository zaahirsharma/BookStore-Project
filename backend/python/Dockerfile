FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt \
    && groupadd --gid 10001 bookstore \
    && useradd --uid 10001 --gid 10001 bookstore \
    && install -d -o bookstore -g bookstore /data/bills
COPY bookstore bookstore
USER 10001:10001
CMD ["python", "-m", "bookstore"]
