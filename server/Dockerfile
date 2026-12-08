FROM python:3.12-slim
WORKDIR /app
COPY station.py station_csv.py /app/
ENV PYTHONUNBUFFERED=1 NOISEMONITOR_BIND=0.0.0.0 NOISEMONITOR_DATA=/data
EXPOSE 8080
CMD ["python","station.py"]
