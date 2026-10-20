FROM python:3.12-slim
WORKDIR /app
COPY agent/codingstar_agent ./codingstar_agent
COPY agent/knowledge ./knowledge
ENV AGENT_HOST=0.0.0.0 PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
USER 10001:10001
EXPOSE 8001
CMD ["python", "-m", "codingstar_agent"]
