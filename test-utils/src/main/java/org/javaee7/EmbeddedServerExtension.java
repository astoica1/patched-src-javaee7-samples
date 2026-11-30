package org.javaee7;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.jboss.arquillian.container.spi.event.container.AfterStart;
import org.jboss.arquillian.container.spi.event.container.BeforeDeploy;
import org.jboss.arquillian.core.api.annotation.Observes;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.Node;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.WebArchive;

/**
 * Arquillian extension that works around differences of the embedded Payara server, only active for
 * <code>javaEEServer=payara-embedded</code>:
 * <ul>
 * <li>The embedded server doesn't run Mojarra's FacesInitializer for the deployed applications, so Faces is never
 * initialized and the Faces Servlet fails to load. Mojarra's ConfigureListener is registered in the web.xml of web
 * archives that declare the Faces Servlet.
 * <li>The domain of some embedded Payara versions has no default JMS connection factory, so it's created after the
 * server has started.
 * </ul>
 */
public class EmbeddedServerExtension implements LoadableExtension {

    private static final String WEB_XML = "WEB-INF/web.xml";
    private static final String FACES_SERVLET = "javax.faces.webapp.FacesServlet";
    private static final String CONFIGURE_LISTENER = "com.sun.faces.config.ConfigureListener";

    @Override
    public void register(ExtensionBuilder builder) {
        if ("payara-embedded".equals(System.getProperty("javaEEServer"))) {
            builder.observer(FacesListenerObserver.class);
            builder.observer(DefaultJmsResourcesObserver.class);
        }
    }

    /**
     * Observes the deployment rather than using an ApplicationArchiveProcessor, as the latter is not called for
     * archives that are not testable (i.e. deployed with testable = false).
     */
    public static class FacesListenerObserver {

        public void beforeDeploy(@Observes BeforeDeploy event) {
            Archive<?> archive = event.getDeployment().getArchive();
            if (!(archive instanceof WebArchive)) {
                return;
            }

            Node node = archive.get(WEB_XML);
            if (node == null || node.getAsset() == null) {
                return;
            }

            String webXml = read(node);
            if (!webXml.contains(FACES_SERVLET) || webXml.contains(CONFIGURE_LISTENER)) {
                return;
            }

            int servlet = webXml.indexOf("<servlet>");
            if (servlet < 0) {
                return;
            }

            String listener = "<listener><listener-class>" + CONFIGURE_LISTENER + "</listener-class></listener>\n    ";
            archive.delete(WEB_XML);
            archive.add(new StringAsset(webXml.substring(0, servlet) + listener + webXml.substring(servlet)), WEB_XML);
        }

        private static String read(Node node) {
            try (InputStream in = node.getAsset().openStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Could not read " + WEB_XML, e);
            }
        }
    }

    /**
     * The domain of the embedded server of some Payara versions has no default JMS connection factory, which is what
     * java:comp/DefaultJMSConnectionFactory refers to. Create it when the embedded server has started.
     */
    public static class DefaultJmsResourcesObserver {

        public void afterStart(@Observes AfterStart event) {
            try {
                Object locator = Class.forName("org.glassfish.internal.api.Globals").getMethod("getDefaultHabitat").invoke(null);
                Class<?> commandRunnerClass = Class.forName("org.glassfish.embeddable.CommandRunner");
                Object commandRunner = locator.getClass()
                                              .getMethod("getService", Class.class, java.lang.annotation.Annotation[].class)
                                              .invoke(locator, commandRunnerClass, new java.lang.annotation.Annotation[0]);

                Object result = commandRunnerClass.getMethod("run", String.class, String[].class)
                                                  .invoke(commandRunner, "create-jms-resource",
                                                          new String[] { "--restype", "javax.jms.ConnectionFactory", "jms/__defaultConnectionFactory" });

                System.out.println("create-jms-resource jms/__defaultConnectionFactory: "
                        + result.getClass().getMethod("getExitStatus").invoke(result) + " "
                        + result.getClass().getMethod("getOutput").invoke(result));
            } catch (ReflectiveOperationException | RuntimeException e) {
                System.err.println("Could not create the default JMS connection factory: " + e);
            }
        }
    }
}
