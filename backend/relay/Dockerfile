FROM golang:1.24-alpine AS builder
WORKDIR /src
COPY go.mod ./
COPY cmd ./cmd
COPY internal ./internal
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/confluo-relay ./cmd/confluo-relay

FROM alpine:3.21
RUN apk add --no-cache ca-certificates && adduser -D -u 1000 confluo
COPY --from=builder /out/confluo-relay /usr/local/bin/confluo-relay
USER 1000:1000
ENTRYPOINT ["/usr/local/bin/confluo-relay"]
CMD ["client"]
