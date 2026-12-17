# AquaData LSDFMS: imagen para un servidor virtual cloud (un nodo, paralelismo multihilo).
# Construir:  docker build -t aquadata-lsdfms proyecto-simulador
# Ejecutar:   docker run -d -p 8080:8080 -v aquadata:/data -e AQUADATA_TOKEN=<secreto> aquadata-lsdfms
# Para entrar con un nombre o IP distinto de localhost: -e AQUADATA_HOSTS=<nombre o IP>

FROM eclipse-temurin:17-jdk AS compilacion
WORKDIR /app
COPY src ./src
RUN mkdir out && javac -encoding UTF-8 -d out src/lsdfms/*.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=compilacion /app/out ./out
COPY web ./web
# El servidor no necesita root: corre con un usuario propio que solo es duenio de /data.
RUN useradd --system --home-dir /data --shell /usr/sbin/nologin aquadata \
    && mkdir -p /data && chown aquadata:aquadata /data
ENV AQUADATA_DIR=/data/datos \
    AQUADATA_RESULTADOS=/data/resultados \
    AQUADATA_HOST=0.0.0.0 \
    AQUADATA_PORT=8080 \
    AQUADATA_ENTORNO="contenedor Docker"
VOLUME /data
USER aquadata
EXPOSE 8080
# Sin curl en la imagen: /health por /dev/tcp de bash.
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /health HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && head -1 <&3 | grep -q ' 200 '"]
# Sin AQUADATA_TOKEN el servidor se niega a escuchar en 0.0.0.0 (las operaciones modifican datos).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-cp", "out", "lsdfms.Main", "servidor-web"]
