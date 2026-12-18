/** Portions Copyright Payara Services Limited **/
package org.javaee7;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Various high level Java EE 7 samples specific operations to execute against
 * the various servers used for running the samples
 *
 * @author arjan
 *
 */
public class ServerOperations {

    private static final Logger logger = Logger.getLogger(ServerOperations.class.getName());

    /**
     * Add the default test user and credentials to the identity store of
     * supported containers
     */
    public static void addUsersToContainerIdentityStore() {

        // TODO: abstract adding container managed users to utility class
        // TODO: consider PR for sending CLI commands to Arquillian

        String javaEEServer = System.getProperty("javaEEServer");

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            System.out.println("Adding user for glassfish-remote");

            List<String> cmd = new ArrayList<>();

            cmd.add("create-file-user");
            cmd.add("--groups");
            cmd.add("g1");
            cmd.add("--passwordfile");
            cmd.add(Paths.get("").toAbsolutePath() + "/src/test/resources/password.txt");

            cmd.add("u1");

            CliCommands.payaraGlassFish(cmd);
        } else if ("payara-embedded".equals(javaEEServer)) {
            addUserToEmbeddedFileRealm("u1", "p1", "g1");
        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }

        // TODO: support other servers than Payara and GlassFish

        // WildFly ./bin/add-user.sh -a -u u1 -p p1 -g g1
    }

    /**
     * The embedded server runs in the test JVM, so the file realm can be called directly. Reflection is used
     * as the embedded server is not a dependency of this module.
     */
    private static void addUserToEmbeddedFileRealm(String user, String password, String group) {
        try {
            Object realm = Class.forName("com.sun.enterprise.security.auth.realm.Realm")
                                .getMethod("getInstance", String.class)
                                .invoke(null, "file");

            realm.getClass()
                 .getMethod("addUser", String.class, char[].class, String[].class)
                 .invoke(realm, user, password.toCharArray(), new String[] { group });

            realm.getClass().getMethod("persist").invoke(realm);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not add user to embedded file realm", e);
        }
    }

    public static void addCertificateToContainerTrustStore(Certificate clientCertificate) {

        String javaEEServer = System.getProperty("javaEEServer");

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            String gfHome = CliCommands.getPayaraHome();
            if (gfHome == null) {
                logger.info("Neither payara.home nor com.sun.aas.productRoot specified");
                return;
            }

            Path gfHomePath = Paths.get(gfHome);
            if (!gfHomePath.toFile().exists()) {
                logger.severe("payara.home at " + gfHome + " does not exists");
                return;
            }

            if (!gfHomePath.toFile().isDirectory()) {
                logger.severe("payara.home at " + gfHome + " is not a directory");
                return;
            }

            String domain = System.getProperty("payara.domain.name");
            if (domain == null) {
                domain = getPayaraDomainFromServer();
                logger.info("Using domain \"" + domain + "\" obtained from server. If this is not correct use -Dpayara.domain.name to override.");
            }

            Path cacertsPath = gfHomePath.resolve("glassfish/domains/" + domain + "/config/cacerts.jks");

            if (!cacertsPath.toFile().exists()) {
                logger.severe("The container trust store at " + cacertsPath.toAbsolutePath() + " does not exists");
                logger.severe("Is the domain \"" + domain + "\" correct?");
                return;
            }

            logger.info("*** Adding certificate to container trust store: " + cacertsPath.toAbsolutePath());

            KeyStore keyStore = null;
            try (InputStream in = new FileInputStream(cacertsPath.toAbsolutePath().toFile())) {
                keyStore = KeyStore.getInstance("JKS");
                keyStore.load(in, "changeit".toCharArray());

                keyStore.setCertificateEntry("arquillianClientTestCert", clientCertificate);

                keyStore.store(new FileOutputStream(cacertsPath.toAbsolutePath().toFile()), "changeit".toCharArray());
            } catch (KeyStoreException | NoSuchAlgorithmException | CertificateException | IOException e) {
                throw new IllegalStateException(e);
            }

            restartContainer(domain);
        } else if (isEmbedded()) {
            addCertificateToEmbeddedTrustStore(clientCertificate);
        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }

    }

    public static boolean isEmbedded() {
        return "payara-embedded".equals(System.getProperty("javaEEServer"));
    }

    /**
     * The embedded server listens for HTTPS on 8182, while a remote server uses 8181.
     */
    public static int getContainerHttpsPort() {
        return isEmbedded() ? 8182 : 8181;
    }

    /**
     * The embedded server can't be restarted by code, so the trust store of its instance is updated in place and
     * the HTTPS listener is then reconfigured so it re-reads the trust store.
     */
    private static void addCertificateToEmbeddedTrustStore(Certificate clientCertificate) {
        String trustStore = System.getProperty("javax.net.ssl.trustStore");
        if (trustStore == null) {
            trustStore = System.getProperty("com.sun.aas.instanceRoot") + "/config/cacerts.jks";
        }
        logger.info("*** Adding certificate to embedded container trust store: " + trustStore);

        try {
            KeyStore keyStore = KeyStore.getInstance("JKS");
            try (InputStream in = new FileInputStream(trustStore)) {
                keyStore.load(in, "changeit".toCharArray());
            }
            keyStore.setCertificateEntry("arquillianClientTestCert", clientCertificate);
            try (FileOutputStream out = new FileOutputStream(trustStore)) {
                keyStore.store(out, "changeit".toCharArray());
            }
        } catch (KeyStoreException | NoSuchAlgorithmException | CertificateException | IOException e) {
            throw new IllegalStateException(e);
        }

        reloadEmbeddedHttpsListener();
    }

    /**
     * Toggling a property of the HTTPS listener makes the server rebuild its SSL context.
     */
    public static void reloadEmbeddedHttpsListener() {
        String ssl = "configs.config.server-config.network-config.protocols.protocol.https-listener.ssl.";
        runEmbeddedCommand("set", ssl + "ssl3-enabled=true");
        runEmbeddedCommand("set", ssl + "ssl3-enabled=false");
    }

    /**
     * Runs an asadmin command inside the embedded server, which runs in the test JVM. Reflection is used as the
     * embedded server is not a dependency of this module.
     */
    public static int runEmbeddedCommand(String command, String... operands) {
        try {
            Object locator = Class.forName("org.glassfish.internal.api.Globals")
                                  .getMethod("getDefaultBaseServiceLocator")
                                  .invoke(null);
            Class<?> locatorClass = Class.forName("org.glassfish.hk2.api.ServiceLocator");
            Class<?> runnerClass = Class.forName("org.glassfish.api.admin.CommandRunner");
            Class<?> reportClass = Class.forName("org.glassfish.api.ActionReport");
            Class<?> parametersClass = Class.forName("org.glassfish.api.admin.ParameterMap");

            Object runner = locatorClass.getMethod("getService", Class.class, java.lang.annotation.Annotation[].class)
                                        .invoke(locator, runnerClass, new java.lang.annotation.Annotation[0]);
            Object report = locatorClass.getMethod("getService", Class.class, String.class, java.lang.annotation.Annotation[].class)
                                        .invoke(locator, reportClass, "plain", new java.lang.annotation.Annotation[0]);

            Object parameters = parametersClass.newInstance();
            for (String operand : operands) {
                parametersClass.getMethod("add", Object.class, Object.class).invoke(parameters, "DEFAULT", operand);
            }

            // The commands need an authorized subject, which is the one the server uses for its own internal commands
            Class<?> adminClass = Class.forName("org.glassfish.internal.api.InternalSystemAdministrator");
            Object admin = locatorClass.getMethod("getService", Class.class, java.lang.annotation.Annotation[].class)
                                       .invoke(locator, adminClass, new java.lang.annotation.Annotation[0]);
            Object subject = adminClass.getMethod("getSubject").invoke(admin);

            Object invocation = runnerClass.getMethod("getCommandInvocation", String.class, reportClass, javax.security.auth.Subject.class)
                                           .invoke(runner, command, report, subject);
            // Use the public interface, as the implementation class isn't accessible
            Class<?> invocationClass = Class.forName("org.glassfish.api.admin.CommandRunner$CommandInvocation");
            invocation = invocationClass.getMethod("parameters", parametersClass).invoke(invocation, parameters);
            invocationClass.getMethod("execute").invoke(invocation);

            Object exitCode = reportClass.getMethod("getActionExitCode").invoke(report);
            System.out.println("Embedded " + command + " " + java.util.Arrays.toString(operands) + " -> " + exitCode
                    + " " + reportClass.getMethod("getMessage").invoke(report));
            if ("SUCCESS".equals(String.valueOf(exitCode))) {
                for (String operand : operands) {
                    reloadEmbeddedCertificateRealm(operand);
                }
                return 0;
            }
            return 1;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not run command in embedded server", e);
        }
    }

    public static URL toContainerHttps(URL url) {
        if ("https".equals(url.getProtocol())) {
            return url;
        }

        String javaEEServer = System.getProperty("javaEEServer");

        // String protocol, String host, int port, String file

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer) || isEmbedded()) {

            try {
                URL httpsUrl = new URL(
                    "https",
                    url.getHost(),
                    getContainerHttpsPort(),
                    url.getFile()
                );

                System.out.println("Changing base URL from " + url + " into " + httpsUrl);

                return httpsUrl;

            } catch (MalformedURLException e) {
                System.out.println("Failure creating HTTPS URL");
                e.printStackTrace();
                logger.log(Level.SEVERE, "Failure creating HTTPS URL", e);
            }

        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }

        return null;
    }

    private static String getPayaraDomainFromServer() {
    	System.out.println("Getting Payara domain from server");

    	List<String> output = new ArrayList<>();
        List<String> cmd = new ArrayList<>();

        cmd.add("list-domains");

        CliCommands.payaraGlassFish(cmd, output);

        String domain = null;
        for (String line : output) {
            if (line.contains(" not running")) {
                continue;
            }

            if (line.contains(" running")) {
                domain = line.substring(0, line.lastIndexOf(" running"));
                break;
            }
        }

        if (domain == null) {
            throw new IllegalStateException("Running domain could not be obtained for target Payara. Please specify explicitly using -Dpayara.domain.name");
        }

        return domain;
    }

    public static void addContainerSystemProperty(String key, String value) {
        String javaEEServer = System.getProperty("javaEEServer");

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            System.out.println("Adding system property");

            List<String> cmd = new ArrayList<>();

            cmd.add("create-jvm-options");
            cmd.add("-D" + key + "=\"" + value + "\"");

            CliCommands.payaraGlassFish(cmd);

        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }
    }

    public static void restartContainer() {
        restartContainer(null);
    }

    public static void restartContainer(String domain) {
        // Arquillian connectors can stop/start already, but not on demand by code

        String javaEEServer = System.getProperty("javaEEServer");

        if (isEmbedded()) {
            System.out.println("Embedded server can't be restarted by code, skipping restart");
        } else if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            System.out.println("Restarting domain");

            List<String> cmd = new ArrayList<>();

            cmd.add("restart-domain");

            String restartDomain = domain;
            if (restartDomain == null) {
                restartDomain = System.getProperty("payara.domain.name");
            }

            if (restartDomain == null) {
                restartDomain = getPayaraDomainFromServer();
            }

            cmd.add(restartDomain);

            CliCommands.payaraGlassFish(cmd);

            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }

        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }
    }

    public static void restartContainerDebug() {
        // Arquillian connectors can stop/start already, but not on demand by code

        String javaEEServer = System.getProperty("javaEEServer");

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            System.out.println("Stopping domain");

            List<String> cmd = new ArrayList<>();

            cmd.add("stop-domain");

            CliCommands.payaraGlassFish(cmd);

            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }

            System.out.println("Starting domain");

            cmd = new ArrayList<>();

            cmd.add("start-domain");

            CliCommands.payaraGlassFish(cmd);

            System.out.println("Command returned");

            try {
                Thread.sleep(10000);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }

            System.out.println("After sleep");
        }
    }

    public static void setupContainerJDBCIDigestIdentityStore() {

        String javaEEServer = System.getProperty("javaEEServer");

        if ("glassfish-remote".equals(javaEEServer) || "payara-remote".equals(javaEEServer)) {

            System.out.println("Setting up container JDBC identity store for " + javaEEServer);

            List<String> cmd = new ArrayList<>();

            cmd.add("create-auth-realm");
            cmd.add("--classname");
            cmd.add("com.sun.enterprise.security.auth.realm.jdbc.JDBCRealm");
            cmd.add("--property");
            cmd.add(
                "jaas-context=jdbcDigestRealm:" +
                "encoding=HASHED:" +
                "password-column=password:" +
                "datasource-jndi=java\\:comp/DefaultDataSource:" +
                "group-table=grouptable:"+
                "charset=UTF-8:" +
                "user-table=usertable:" +
                "group-name-column=groupname:" +
                "digest-algorithm=None:" +
                "user-name-column=username");

            cmd.add("eesamplesdigestrealm");

            CliCommands.payaraGlassFish(cmd);
        } else {
            if (javaEEServer == null) {
                System.out.println("javaEEServer not specified");
            } else {
                System.out.println(javaEEServer + " not supported");
            }
        }

        // TODO: support other servers than Payara and GlassFish

        // WildFly ./bin/add-user.sh -a -u u1 -p p1 -g g1
    }

    /**
     * The certificate realm reads its properties from its own copy, which a restart refreshes on a normal server.
     * When a property of the certificate realm is set, that copy is updated so the embedded server uses the new value.
     */
    private static void reloadEmbeddedCertificateRealm(String setOperand) {
        String prefix = "configs.config.server-config.security-service.auth-realm.certificate.property.";
        if (!setOperand.startsWith(prefix) || !setOperand.contains("=")) {
            return;
        }

        try {
            String name = setOperand.substring(prefix.length(), setOperand.indexOf('='));
            String value = setOperand.substring(setOperand.indexOf('=') + 1);

            Class<?> realmClass = Class.forName("com.sun.enterprise.security.auth.realm.Realm");
            Object realm = realmClass.getMethod("getInstance", String.class).invoke(null, "certificate");
            realmClass.getMethod("setProperty", String.class, String.class).invoke(realm, name, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not update embedded certificate realm", e);
        }
    }
}
