FROM python:3.12-slim
WORKDIR /app
COPY agent/requirements.lock ./requirements.lock
RUN pip install --no-cache-dir --require-hashes -r requirements.lock \
    && mkdir -p /app/.runtime/nacos \
    && chown -R 10001:10001 /app/.runtime
COPY agent/codingstar_agent ./codingstar_agent
COPY agent/problem_agent ./problem_agent
COPY agent/knowledge ./knowledge
ENV AGENT_HOST=0.0.0.0 PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
USER 10001:10001
EXPOSE 8001
HEALTHCHECK --interval=15s --timeout=3s --start-period=30s --retries=3 \
    CMD python -c "import os,urllib.request; urllib.request.urlopen('http://127.0.0.1:'+os.getenv('AGENT_PORT','8001')+'/ready', timeout=2).close()"
CMD ["python", "-m", "codingstar_agent"]
