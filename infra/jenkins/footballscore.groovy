import hudson.model.Cause
import hudson.model.CauseAction
import hudson.plugins.git.BranchSpec
import hudson.plugins.git.GitSCM
import hudson.plugins.git.UserRemoteConfig
import jenkins.model.Jenkins
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def jenkins = Jenkins.get()
def job = jenkins.getItem('FootballScore')
if (job == null) {
    def url = System.getenv('JENKINS_GIT_URL')
    def branch = System.getenv('JENKINS_GIT_BRANCH')
    def credentials = System.getenv('JENKINS_GIT_CREDENTIALS_ID') ?: null
    def remote = new UserRemoteConfig(url, 'origin', null, credentials)
    def scm = new GitSCM([remote], [new BranchSpec("*/${branch}")], false, [], null, null, [])
    def definition = new CpsScmFlowDefinition(scm, 'Jenkinsfile')
    definition.setLightweight(false)

    job = jenkins.createProject(WorkflowJob, 'FootballScore')
    job.setDefinition(definition)
    job.save()
}
if (jenkins.getInstallState().isSetupComplete()) {
    job.scheduleBuild2(0, new CauseAction(new Cause.RemoteCause('localhost', 'Jenkins startup')))
}
