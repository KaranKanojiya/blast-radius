FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 shop
USER shop
WORKDIR /app
COPY target/shop.jar app.jar
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]
