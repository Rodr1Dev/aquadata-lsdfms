# AquaData LSDFMS: imagen para un servidor virtual cloud (un nodo, paralelismo multihilo).
# Construir:  docker build -t aquadata-lsdfms proyecto-simulador
# Ejecutar:   docker run -d -p 8080:8080 -v aquadata:/data -e AQUADATA_TOKEN=<secreto> aquadata-lsdfms

FROM eclipse-temurin:17-jdk AS compilacion
WORKDIR /app
COPY src ./src
RUN mkdir out && javac -encoding UTF-8 -d out src/lsdfms/*.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=compilacion /app/out ./out
COPY web ./web
ENV AQUADATA_DIR=/data/datos \
    AQUADATA_RESULTADOS=/data/resultados \
    AQUADATA_HOST=0.0.0.0 \
    AQUADATA_PORT=8080 \
    AQUADATA_ENTORNO="contenedor Docker"
VOLUME /data
EXPOSE 8080
# Sin AQUADATA_TOKEN el servidor se niega a escuchar en 0.0.0.0 (las operaciones modifican datos).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-cp", "out", "lsdfms.Main", "servidor-web"]
