# Community MinIO upstream source release; no dependency on withdrawn binary images.
FROM golang:1.24.8-alpine AS build
RUN apk add --no-cache git ca-certificates
ARG MINIO_RELEASE=RELEASE.2025-10-15T17-29-55Z
WORKDIR /src
RUN git clone --depth 1 --branch "$MINIO_RELEASE" https://github.com/minio/minio.git . && \
    test "$(git rev-parse HEAD)" = "9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a"
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w" -o /out/minio .
FROM alpine:3.22
RUN apk add --no-cache ca-certificates && mkdir -p /data && chown 10001:10001 /data
COPY --from=build /out/minio /usr/local/bin/minio
COPY --from=build /src/LICENSE /usr/share/licenses/minio/LICENSE
USER 10001:10001
EXPOSE 9000
VOLUME ["/data"]
ENTRYPOINT ["minio"]
CMD ["server","/data","--address",":9000","--console-address",":9001"]
