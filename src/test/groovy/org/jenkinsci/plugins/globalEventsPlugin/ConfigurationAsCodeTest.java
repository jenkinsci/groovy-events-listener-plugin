package org.jenkinsci.plugins.globalEventsPlugin;

import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.model.CNode;
import io.jenkins.plugins.casc.model.Mapping;
import org.junit.Rule;
import org.junit.Test;

import static io.jenkins.plugins.casc.misc.Util.getUnclassifiedRoot;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ConfigurationAsCodeTest {

    @Rule
    public JenkinsConfiguredWithCodeRule j = new JenkinsConfiguredWithCodeRule();

    @Test
    @ConfiguredWithCode("casc.yaml")
    public void importsConfiguration() {
        GlobalEventsPlugin.DescriptorImpl descriptor = GlobalEventsPlugin.getSingletonDescriptor();

        assertEquals("log.info(\"hello ${event}\")", descriptor.getOnEventGroovyCode());
        assertEquals(0, descriptor.getScheduleTime());
        assertTrue(descriptor.getDisableSynchronization());
        assertEquals("/tmp/a, /tmp/b", descriptor.getClassPath());
    }

    @Test
    @ConfiguredWithCode("casc.yaml")
    public void exportsConfiguration() throws Exception {
        ConfiguratorRegistry registry = ConfiguratorRegistry.get();
        ConfigurationContext context = new ConfigurationContext(registry);
        CNode root = getUnclassifiedRoot(context);
        assertNotNull(root);

        Mapping exported = root.asMapping().get("globalEventsPlugin").asMapping();
        assertEquals("log.info(\"hello ^${event}\")", exported.get("onEventGroovyCode").asScalar().getValue());
        assertEquals("true", exported.get("disableSynchronization").asScalar().getValue());
    }
}
