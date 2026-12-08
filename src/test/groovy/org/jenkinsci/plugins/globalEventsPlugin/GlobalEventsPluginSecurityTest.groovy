package org.jenkinsci.plugins.globalEventsPlugin

import hudson.model.Descriptor
import hudson.security.csrf.DefaultCrumbIssuer
import jenkins.model.Jenkins
import org.htmlunit.HttpMethod
import org.htmlunit.Page
import org.htmlunit.RefreshHandler
import org.htmlunit.WebRequest
import org.junit.Rule
import org.junit.Test
import org.jvnet.hudson.test.JenkinsRule
import org.jvnet.hudson.test.MockAuthorizationStrategy

/**
 * Security regression tests for the {@code doTestGroovyCode} form-validation endpoint.
 *
 * <p>These tests protect against the unauthenticated / CSRF-able RCE vulnerability where the
 * endpoint compiled and executed arbitrary, unsandboxed Groovy on the controller without a
 * permission check or a POST requirement. They must run at the HTTP layer because both the
 * {@code @RequirePOST} interceptor and the {@link Jenkins#ADMINISTER} check are only enforced by
 * Stapler during request dispatch — a direct method call would bypass them.</p>
 */
class GlobalEventsPluginSecurityTest {

    @Rule
    public JenkinsRule jenkinsRule = new JenkinsRule()

    /** A deliberately harmless script; if it ever executed it would only write a log line. */
    private static final String HARMLESS_SCRIPT = 'log.info("security-regression-test")'

    /**
     * Builds the absolute URL of the descriptor's {@code testGroovyCode} web method, passing the
     * script via the query string so it survives {@code addCrumb} (which resets POST body params).
     */
    private String testGroovyCodeUrl(String script) {
        Descriptor descriptor = jenkinsRule.jenkins.getDescriptorByType(GlobalEventsPlugin.DescriptorImpl)
        String encoded = URLEncoder.encode(script, "UTF-8")
        return jenkinsRule.getURL().toString() + descriptor.getDescriptorUrl() + "/testGroovyCode?onEventGroovyCode=" + encoded
    }

    /**
     * Locks down the instance: anonymous users get nothing, "reader" gets Overall/Read only, and
     * "admin" gets Overall/Administer.
     */
    private void configureSecurity() {
        jenkinsRule.jenkins.setSecurityRealm(jenkinsRule.createDummySecurityRealm())
        MockAuthorizationStrategy strategy = new MockAuthorizationStrategy()
        strategy.grant(Jenkins.READ).everywhere().to("reader")
        strategy.grant(Jenkins.ADMINISTER).everywhere().to("admin")
        jenkinsRule.jenkins.setAuthorizationStrategy(strategy)
    }

    @Test
    void testAnonymousUserCannotExecuteGroovyCode() {
        configureSecurity()
        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.setThrowExceptionOnFailingStatusCode(false)
        // Jenkins' 403 body redirects to the login page (meta-refresh/JS); don't follow it so the
        // original status code can be asserted.
        wc.setRefreshHandler({ Page p, URL u, int s -> } as RefreshHandler)
        wc.getOptions().setJavaScriptEnabled(false)
        wc.getOptions().setRedirectEnabled(false)

        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(HARMLESS_SCRIPT)), HttpMethod.POST)
        wc.addCrumb(req)
        Page page = wc.getPage(req)

        // Anonymous users lack Overall/Read, so access is denied before the endpoint executes.
        assert page.getWebResponse().getStatusCode() == 403
    }

    @Test
    void testReadOnlyUserCannotExecuteGroovyCode() {
        configureSecurity()
        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.login("reader")
        wc.setThrowExceptionOnFailingStatusCode(false)

        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(HARMLESS_SCRIPT)), HttpMethod.POST)
        // A valid crumb is supplied (proven to work by the admin test below), so a 403 here is
        // caused by the ADMINISTER permission check rather than CSRF/crumb validation.
        wc.addCrumb(req)
        Page page = wc.getPage(req)

        assert page.getWebResponse().getStatusCode() == 403
    }

    @Test
    void testGetRequestIsRejectedToPreventCsrf() {
        configureSecurity()
        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.login("admin")
        wc.setThrowExceptionOnFailingStatusCode(false)

        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(HARMLESS_SCRIPT)), HttpMethod.GET)
        Page page = wc.getPage(req)

        // @RequirePOST makes Stapler reject GET with 405 before the method body runs — this is what
        // defeats CSRF via crafted links/images, even for an administrator's browser session.
        assert page.getWebResponse().getStatusCode() == 405
    }

    @Test
    void testPostWithoutCrumbIsRejectedToPreventCsrf() {
        configureSecurity()
        jenkinsRule.jenkins.setCrumbIssuer(new DefaultCrumbIssuer(false))
        String marker = "gelp.csrf.regression." + System.nanoTime()
        System.clearProperty(marker)
        String sideEffectingScript = "System.setProperty('${marker}', 'executed')"

        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.login("admin")
        wc.setThrowExceptionOnFailingStatusCode(false)

        // Deliberately no wc.addCrumb(req): an authenticated admin's browser forged by a third-party
        // page would not have a valid crumb either.
        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(sideEffectingScript)), HttpMethod.POST)
        Page page = wc.getPage(req)

        assert page.getWebResponse().getStatusCode() == 403
        assert System.getProperty(marker) == null

        System.clearProperty(marker)
    }

    @Test
    void testAdministratorCanExecuteGroovyCodeViaPost() {
        configureSecurity()
        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.login("admin")

        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(HARMLESS_SCRIPT)), HttpMethod.POST)
        wc.addCrumb(req)
        Page page = wc.getPage(req)

        // Legitimate admin usage (the "Test Groovy Code" button) must still work after hardening,
        // and the script is genuinely executed — running the admin's script is the plugin's purpose.
        assert page.getWebResponse().getStatusCode() == 200
        assert page.getWebResponse().getContentAsString().contains("Execution completed successfully")
    }

    @Test
    void testAdministratorPostActuallyExecutesTheScript() {
        configureSecurity()
        // A script whose only purpose is an observable side effect: setting a JVM system property.
        // For an administrator the endpoint SHOULD run it, confirming the test capability is retained.
        String marker = "gelp.exec.regression." + System.nanoTime()
        System.clearProperty(marker)
        String sideEffectingScript = "System.setProperty('${marker}', 'executed')"

        JenkinsRule.WebClient wc = jenkinsRule.createWebClient()
        wc.login("admin")
        WebRequest req = new WebRequest(new URL(testGroovyCodeUrl(sideEffectingScript)), HttpMethod.POST)
        wc.addCrumb(req)
        Page page = wc.getPage(req)

        assert page.getWebResponse().getStatusCode() == 200
        // The admin's script executed, so the side effect is observable.
        assert System.getProperty(marker) == "executed"

        System.clearProperty(marker)
    }
}

