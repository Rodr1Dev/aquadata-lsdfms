# AquaData LSDFMS - imagen de ejecucion para un servidor (un solo nodo, paralelismo multihilo)
# Construccion:  docker build -t aquadata-lsdfms .
# Ejecucion:     docker run -p 8080:8080 -v aquadata_datos:/app/datos -v aquadata_resultados:/app/resultados aquadata-lsdfms
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY src ./src
RUN mkdir -p out && javac -encoding UTF-8 -d out $(find src -name '*.java')

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/out ./out
COPY web ./web
COPY docs ./docs
COPY README.md ./
ENV AQUADATA_DIR=/app/datos \
    AQUADATA_RESULTADOS=/app/resultados \
    AQUADATA_PUERTO=8080
VOLUME ["/app/datos", "/app/resultados"]
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java -cp out lsdfms.Main servidor-web --dir \"${AQUADATA_DIR}\" --resultados \"${AQUADATA_RESULTADOS}\" --web web --host 0.0.0.0 --puerto \"${AQUADATA_PUERTO}\""]
