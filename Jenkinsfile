// All application operations use the same project, environment and Compose file.
def appCompose(String command, boolean capture = false) {
    sh(script: 'docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" -f compose.yml ' + command,
       returnStdout: capture)
}

pipeline {
    agent any

    parameters {
        booleanParam(
            name: 'LOW_MEMORY_MODE',
            defaultValue: false,
            description: 'Stop previous deployment before build to save RAM'
        )
    }

    options {
        skipDefaultCheckout()
        disableConcurrentBuilds()
        disableResume()
        timestamps()
        timeout(time: 35, unit: 'MINUTES')
        buildDiscarder(logRotator(numToKeepStr: '15'))
    }

    triggers {
        pollSCM('H/2 * * * *')
    }

    environment {
        FOOTBALLSCORE_BUILD_TARGET = 'runtime-ci'
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
                script {
                    env.FOOTBALLSCORE_IMAGE_TAG = "${env.BUILD_NUMBER}-${sh(script: 'git rev-parse --short=12 HEAD', returnStdout: true).trim()}"
                }
            }
        }

        stage('Validate') {
            steps {
                sh '''
                    test -n "$FOOTBALLSCORE_PROJECT"
                    test -n "$JENKINS_PROJECT"
                    test "$FOOTBALLSCORE_PROJECT" != "$JENKINS_PROJECT"
                    test -r "$FOOTBALLSCORE_ENV"
                    test -f compose.yml
                    test -f Dockerfile
                    test -f infra/Dockerfile
                    test -f pom.xml
                    docker info --format '{{.ServerVersion}}'
                '''
                script {
                    appCompose('config --quiet')
                }
            }
        }

        stage('Stop Previous Deployment') {
            when {
                expression { params.LOW_MEMORY_MODE }
            }
            steps {
                script {
                    // Remember only the services that were running before this build.
                    env.PREVIOUS_SERVICES = appCompose('ps --status running --services', true).trim().replace('\n', ' ')
                    if (env.PREVIOUS_SERVICES) {
                        appCompose('stop -t 30 ' + env.PREVIOUS_SERVICES)
                    } else {
                        echo 'FootballScore is already stopped.'
                    }
                }
            }
        }

        stage('Build & Test') {
            steps {
                sh '''
                    # A failed reactor build may never reach clean in later modules.
                    find . -type f -path '*/target/*-reports/TEST-*.xml' -delete
                    mvn -B -ntp -Dmaven.repo.local="$MAVEN_CONFIG/repository" clean verify
                '''
            }
            post {
                always {
                    junit testResults: '**/target/surefire-reports/TEST-*.xml, **/target/failsafe-reports/TEST-*.xml', allowEmptyResults: true
                }
            }
        }

        stage('Build Docker Images') {
            steps {
                script {
                    appCompose('build')
                }
            }
        }

        stage('Deploy') {
            steps {
                script {
                    env.DEPLOY_STARTED = 'true'
                    appCompose('up -d --no-build --wait --wait-timeout 240')
                }
            }
        }

        stage('Health Check') {
            steps {
                script {
                    appCompose('ps')
                    appCompose('''exec -T gateway-service sh -ec '
                        curl -fsS --max-time 10 http://localhost:8088/ >/dev/null
                        curl -fsS --max-time 10 http://keycloak:8080/realms/footballscore/.well-known/openid-configuration >/dev/null
                        redirect=$(curl -sS --max-time 10 -o /dev/null -w "%{redirect_url}" http://localhost:8088/oauth2/authorization/keycloak)
                        case "$redirect" in
                            "$KEYCLOAK_ISSUER"/protocol/openid-connect/auth\\?*) ;;
                            *) echo "Unexpected Gateway OAuth2 redirect"; exit 1 ;;
                        esac
                        # Protected REST endpoint must respond with HTTP 401 without a token.
                        status=$(curl -sS --max-time 10 -o /dev/null -w "%{http_code}" http://demo-rest:8080/api/teams)
                        echo "REST API response without token: HTTP $status"
                        test "$status" = 401
                        curl -fsS --retry 5 --retry-connrefused --retry-delay 2 --max-time 10 http://grafana:3000/api/health >/dev/null
                        curl -fsS --retry 5 --retry-connrefused --retry-delay 2 --max-time 10 http://prometheus:9090/-/ready >/dev/null
                    '\n''')
                }
            }
        }
    }

    post {
        success {
            echo "FootballScore ${env.FOOTBALLSCORE_IMAGE_TAG} deployed and healthy."
        }
        unsuccessful {
            script {
                if (env.DEPLOY_STARTED == 'true') {
                    try {
                        appCompose('ps -a')
                        appCompose('logs --tail 50')
                    } catch (Exception error) {
                        echo "Could not collect deployment diagnostics: ${error.message}"
                    }
                } else if (env.PREVIOUS_SERVICES) {
                    try {
                        echo 'Restoring the previously running application containers.'
                        appCompose('start ' + env.PREVIOUS_SERVICES)
                    } catch (Exception error) {
                        echo "Could not restart previous deployment: ${error.message}"
                    }
                }
                echo 'Pipeline failed or was interrupted. Check the first failing stage.'
            }
        }
    }
}
