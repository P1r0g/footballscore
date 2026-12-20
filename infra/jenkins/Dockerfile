FROM alpine/git:v2.49.1 AS git-source
RUN apk add --no-cache git-daemon

FROM docker:29-cli AS docker
FROM maven:3.9.11-eclipse-temurin-21 AS maven
FROM jenkins/jenkins:lts-jdk21

USER root
COPY --from=docker /usr/local/bin/docker /usr/local/bin/docker
COPY --from=docker /usr/local/libexec/docker/cli-plugins/docker-compose /usr/local/libexec/docker/cli-plugins/docker-compose
COPY --from=docker /usr/local/libexec/docker/cli-plugins/docker-buildx /usr/local/libexec/docker/cli-plugins/docker-buildx
COPY --from=maven /usr/share/maven /opt/maven
ENV PATH="/opt/maven/bin:${PATH}" MAVEN_CONFIG="/var/jenkins_home/.m2"

USER jenkins
COPY --chown=jenkins:jenkins plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt
COPY --chown=jenkins:jenkins footballscore.groovy /usr/share/jenkins/ref/init.groovy.d/footballscore.groovy
