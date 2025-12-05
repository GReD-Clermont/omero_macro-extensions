FROM maven:3.6.3-jdk-11
LABEL org.opencontainers.image.authors="pierre.pouchin@uca.fr"

COPY . /src
WORKDIR /src

CMD ["mvn", "package"]
