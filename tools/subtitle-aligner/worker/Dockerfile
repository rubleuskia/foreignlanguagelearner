# Build with immutable values, for example:
# docker build --build-arg PYTHON_BASE_IMAGE=python@sha256:<digest> \
#   --build-arg FFMPEG_VERSION=<debian-version> --build-arg MODEL_URL=<private-build-url> \
#   --build-arg MODEL_SHA256=<sha256> .
ARG PYTHON_BASE_IMAGE
FROM --platform=$BUILDPLATFORM mcr.microsoft.com/dotnet/sdk:11.0.101@sha256:2a660309f71c98a08ed4f643fa97af262918c1ceb692121c05b08ad9b5e36e01 AS book-dotnet
WORKDIR /app
COPY global.json Directory.Build.props Directory.Build.targets ./
COPY backend/dotnet/ForeignLanguageLearner.Alignment backend/dotnet/ForeignLanguageLearner.Alignment
COPY backend/dotnet/ForeignLanguageLearner.Cloud backend/dotnet/ForeignLanguageLearner.Cloud
COPY backend/dotnet/ForeignLanguageLearner.Exams backend/dotnet/ForeignLanguageLearner.Exams
COPY backend/dotnet/ForeignLanguageLearner.Exams.Authoring backend/dotnet/ForeignLanguageLearner.Exams.Authoring
COPY backend/dotnet/ForeignLanguageLearner.Exams.Packages backend/dotnet/ForeignLanguageLearner.Exams.Packages
COPY backend/dotnet/ForeignLanguageLearner.Exams.Storage backend/dotnet/ForeignLanguageLearner.Exams.Storage
COPY backend/exams/exam.schema.json backend/exams/exam.schema.json
COPY backend/dotnet/ForeignLanguageLearner.PrivateCloud backend/dotnet/ForeignLanguageLearner.PrivateCloud
RUN dotnet publish backend/dotnet/ForeignLanguageLearner.PrivateCloud -c Release -r linux-x64 \
    --self-contained -p:LambdaPackage=true -o /opt/book-worker

FROM ${PYTHON_BASE_IMAGE}

ARG FFMPEG_VERSION
ARG MODEL_URL
ARG MODEL_SHA256

RUN test -n "$FFMPEG_VERSION" && apt-get update \
    && apt-get install -y --no-install-recommends "ffmpeg=${FFMPEG_VERSION}" ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY tools/subtitle-aligner/worker/requirements-worker.lock /tmp/requirements-worker.lock
RUN pip install --no-cache-dir --require-hashes -r /tmp/requirements-worker.lock

RUN test -n "$MODEL_URL" && test -n "$MODEL_SHA256" \
    && mkdir -p /opt/models \
    && curl --fail --silent --show-error --location "$MODEL_URL" --output /opt/models/base.pt \
    && echo "$MODEL_SHA256  /opt/models/base.pt" | sha256sum --check --strict

COPY tools/subtitle-aligner/align.py tools/subtitle-aligner/guided.py /app/tools/subtitle-aligner/
COPY --from=book-dotnet /opt/book-worker /opt/book-worker
ARG SOURCE_REVISION
LABEL io.fll.worker.contracts="alignment-input-v1,book-queue-v1,catalog-chapters-v1,book-worker-dotnet-v1,alignment-worker-dotnet-v1" \
      org.opencontainers.image.revision="${SOURCE_REVISION}"
ENV PYTHONPATH=/app MODEL_DIR=/opt/models PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
USER 65532:65532
ENTRYPOINT ["/opt/book-worker/ForeignLanguageLearner.PrivateCloud"]
CMD ["worker"]
