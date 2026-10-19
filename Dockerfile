# BatchWise server: multi-arch (amd64/arm64) image for NAS, Pi or VPS.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew :server:installDist --no-daemon -q

FROM eclipse-temurin:17-jre
RUN useradd --system --uid 10001 batchwise && mkdir /data && chown batchwise /data
COPY --from=build /src/server/build/install/batchwise-server /opt/batchwise
USER batchwise
ENV BATCHWISE_DATA_DIR=/data \
    BATCHWISE_PORT=8484
EXPOSE 8484
VOLUME /data
ENTRYPOINT ["/opt/batchwise/bin/batchwise-server"]
CMD ["serve"]
