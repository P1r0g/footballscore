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
    }

    triggers {
        pollSCM('H/2 * * * *')
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
            }
        }

        stage('Stop Previous Deployment') {
	    when {
                expression {
                    params.LOW_MEMORY_MODE == true
                }
            }
            steps {
                sh '''
                    running=$(docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" ps --status running -q)

                    if [ -n "$running" ]; then
                        docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" stop -t 30
                    else
                        echo "FootballScore is already stopped."
                    fi
                '''
            }
        }

        stage('Build') {
            steps {
                sh 'mvn -B -ntp -Dmaven.repo.local="$MAVEN_CONFIG/repository" clean test-compile'
            }
        }

        stage('Test') {
            steps {
                sh 'mvn -B -ntp -Dmaven.repo.local="$MAVEN_CONFIG/repository" test'
            }
            post {
                always {
                    junit testResults: '**/target/surefire-reports/TEST-*.xml', allowEmptyResults: false
                }
            }
        }

        stage('Docker Build') {
            steps {
                sh 'docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" build'
            }
        }

        stage('Deploy') {
            steps {
                sh 'docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" up -d --no-build'
            }
        }

        stage('Health Check') {
            steps {
                sh '''
                    docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" start --wait --wait-timeout 240
                    docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" exec -T gateway-service curl -fsS http://keycloak:8080/realms/footballscore/.well-known/openid-configuration >/dev/null
                    docker compose --env-file "$FOOTBALLSCORE_ENV" -p "$FOOTBALLSCORE_PROJECT" ps
                '''
            }
        }
    }

    post {
        success {
            echo 'FootballScore deployed and healthy.'
        }
        unsuccessful {
            echo 'Pipeline failed or was interrupted. Check the first failing stage.'
        }
    }
}
