/** Copyright Payara Services Limited **/
package org.javaee7.servlet.security.clientcert;

import org.htmlunit.TextPage;
import org.htmlunit.WebClient;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import static java.math.BigInteger.ONE;
import java.net.MalformedURLException;
import java.net.URL;
import java.security.KeyPair;
import java.security.Provider;
import java.security.Security;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import static java.time.Instant.now;
import static java.time.temporal.ChronoUnit.DAYS;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import static java.util.logging.Level.FINEST;
import java.util.logging.Logger;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.commons.logging.impl.Jdk14Logger;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.javaee7.CliCommands;
import org.javaee7.ServerOperations;
import static org.javaee7.ServerOperations.addCertificateToContainerTrustStore;
import static org.javaee7.ServerOperations.addContainerSystemProperty;
import static org.javaee7.ServerOperations.restartContainer;
import org.jboss.arquillian.container.test.api.Deployment;
import org.jboss.arquillian.junit.Arquillian;
import org.jboss.arquillian.test.api.ArquillianResource;
import static org.jboss.shrinkwrap.api.ShrinkWrap.create;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.After;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.omnifaces.utils.Lang.isEmpty;
import org.omnifaces.utils.security.Certificates;
import static org.omnifaces.utils.security.Certificates.createTempJKSKeyStore;
import static org.omnifaces.utils.security.Certificates.createTempJKSTrustStore;
import static org.omnifaces.utils.security.Certificates.generateRandomRSAKeys;
import static org.omnifaces.utils.security.Certificates.getCertificateChainFromServer;

/**
 * 
 * A remote server test to test the functionality of a CertificateRealm property
 * in Payara server that allows deployed apps to grant role mapping through
 * use of Common Name value ONLY rather than a full certificate comparison
 *
 * @author Cuba Stanley
 */
@RunWith(Arquillian.class)
public class SecureServletWithCommonNameTest {
    private static Logger log = Logger.getLogger(SecureServletWithCommonNameTest.class.getName());

    private static final String WEBAPP_SRC = "src/main/webapp";

    @ArquillianResource
    private URL base;

    private URL baseHttps;
    private WebClient webClient;
    private static String clientKeyStorePath;

    @Deployment(testable = false)
    public static WebArchive createDeployment() throws FileNotFoundException, IOException {

        System.out.println("\n*********** DEPLOYMENT START ***************************");
        
        Security.addProvider(new BouncyCastleProvider());

        // Enable to get detailed logging about the SSL handshake on the client
        // For an explanation of the TLS handshake see: https://tls.ulfheim.net
        if (System.getProperty("ssl.debug") != null) {
            enableSSLDebug();
        }
        

        System.out.println("################################################################");

        // ### Generate keys for the client, create a certificate, and add those to a new local key store

        // Generate a Private/Public key pair for the client
        KeyPair clientKeyPair = generateRandomRSAKeys();

        // Create a certificate containing the client public key and signed with the private key
        X509Certificate clientCertificate = createSelfSignedCertificate(clientKeyPair);

        // Create a new local key store containing the client private key and the certificate
        clientKeyStorePath = createTempJKSKeyStore(clientKeyPair.getPrivate(), clientCertificate);
        
        // Enable to get detailed logging about the SSL handshake on the server
        
        if (System.getProperty("ssl.debug") != null) {
            System.out.println("Setting server SSL debug on");
            addContainerSystemProperty("javax.net.debug", "ssl:handshake");
        }
        
        // Only test TLS v1.2 for now
        System.setProperty("jdk.tls.client.protocols", "TLSv1.2");
        
        // Make sure the server is running (a managed server is only started by Arquillian after this method),
        // as the set command below needs a running server
        restartContainer();

        //Enable flag to allow connection through common name onlys
        List<String> cmd = new ArrayList<>();

        cmd.add("set");
        cmd.add("configs.config.server-config.security-service.auth-realm.certificate.property.common-name-as-principal-name=true");

        CliCommands.payaraGlassFish(cmd);

        restartContainer();

        // Add the client certificate that we just generated to the trust store of the server.
        // That way the server will trust our certificate.
        // Set the actual domain used with -Dpayara.domain.name=[domain name]
        addCertificateToContainerTrustStore(clientCertificate);

        // Also add the server's certificate to the client's trust store
        // This is needed because the server is using a self-signed certificate

        // Get the server's certificate chain
        X509Certificate[] serverCerts = getCertificateChainFromServer("localhost", ServerOperations.getContainerHttpsPort());

        // Create a temporary trust store with the server's certificate
        String trustStorePath = createTempJKSTrustStore(serverCerts);
        if (!ServerOperations.isEmbedded()) {
            // The embedded server shares this JVM, and would then use this trust store instead of its own
            System.setProperty("javax.net.ssl.trustStore", trustStorePath);
        }
        System.out.println("Using custom trust store with server certificate at: " + trustStorePath);;
        
        System.out.println("Adding user for glassfish-remote");

        return create(WebArchive.class)
                .addClasses(SecureServletWithCommonName.class)
                .addAsWebInfResource((new File(WEBAPP_SRC + "/WEB-INF", "web.xml")))
                .addAsWebInfResource((new File(WEBAPP_SRC + "/WEB-INF", "glassfish-web.xml")));
    }

    @Before
    public void setup() throws IOException {
        
        System.out.println("\n*********** SETUP START ***************************");
        
        webClient = new WebClient();

        // Configure SSL settings
        webClient.getOptions().setUseInsecureSSL(true);
        webClient.getOptions().setSSLInsecureProtocol("TLSv1.2");
        webClient.getOptions().setThrowExceptionOnFailingStatusCode(true);

        // Get server's certificate and add to trust store
        URL keyStoreUrl = new File(clientKeyStorePath).toURI().toURL();
        webClient.getOptions().setSSLClientCertificateKeyStore(keyStoreUrl, "changeit", "jks");

        // First get the HTTPS URL for which the server is listening
        baseHttps = ServerOperations.toContainerHttps(base);
        if (baseHttps == null) {
            throw new IllegalStateException("No https URL could be created from " + base);
        }
        
        // ### Ask the server for its certificate and add that to a new local trust store
        
        // Server -> client : the trust store certificates are used to validate the certificate sent
        // by the server
        
        X509Certificate[] serverCertificateChain = getCertificateChainFromServer(baseHttps.getHost(), baseHttps.getPort());
        
        if (!isEmpty(serverCertificateChain)) {
            
            System.out.println("Obtained certificate from server. Storing it in client trust store");
        
            String trustStorePath = createTempJKSTrustStore(serverCertificateChain);
    
            System.out.println("Reading trust store from: " + trustStorePath);
            
            webClient.getOptions().setSSLTrustStore(new File(trustStorePath).toURI().toURL(), "changeit", "jks");
            
            // If the use.cnHost property is active, we try to extract the host from the server
            // certificate and use exactly that host for our requests.
            // This is needed if a server is listening to multiple host names, for instance
            // localhost and example.com. If the certificate is for example.com, we can't
            // use localhost for the request, as that will not be accepted.
            if (System.getProperty("use.cnHost") != null) {
                System.out.println("use.cnHost set. Trying to grab CN from certificate and use as host for requests.");
                baseHttps = getHostFromCertificate(serverCertificateChain, baseHttps);
            }
        } else {
            System.out.println("Could not obtain certificates from server. Continuing without custom truststore");
        }
       
        System.out.println("Using client key store from: " + clientKeyStorePath);

        // Client -> Server : the key store's private keys and certificates are used to sign
        // and sent a reply to the server
        webClient.getOptions().setSSLTrustStore(new File(clientKeyStorePath).toURI().toURL(), "changeit", "jks");
        
        System.out.println("*********** SETUP DONE ***************************\n");
    }

    @After
    public void tearDown() {
        System.out.println("\n*********** POST-TEST CLEANUP ******************\n");
        List<String> cmd = new ArrayList<>();

        cmd.add("set");
        cmd.add("configs.config.server-config.security-service.auth-realm.certificate.property.common-name-as-principal-name=false");
        
        CliCommands.payaraGlassFish(cmd);
        
        webClient.getCookieManager().clearCookies();
        webClient.close();
        
        restartContainer();
        
        System.out.println("\n*********** TEST END ***************************\n");
    }

    @Test
    public void testGetWithCorrectCredentials() throws Exception {
        
        System.out.println("\n*********** TEST START ***************************\n");
        
        try {
            TextPage page = webClient.getPage(baseHttps + "SecureServletWithCommonName");

            log.info(page.getContent());

            System.out.println(page.getContent().toString());
            assertTrue("my GET", page.getContent().contains("principal common name foo"));
        } catch (Exception e) {
            e.printStackTrace();
            throw e;
        }
    }


    // Private methods

    private static X509Certificate createSelfSignedCertificate(KeyPair keys) {
        try {
            Provider provider = new BouncyCastleProvider();
            Security.addProvider(provider);
            return new JcaX509CertificateConverter()
                    .setProvider(provider)
                    .getCertificate(
                            new X509v3CertificateBuilder(
                                    new X500Name("CN=foo, OU=bar, O=kaz, L=zak, ST=lak, C=UK"),
                                    ONE,
                                    Date.from(now()),
                                    Date.from(now().plus(1, DAYS)),
                                    new X500Name("CN=foo, OU=bar, O=kaz, L=zak, ST=lak, C=UK"),
                                    SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()))
                    .build(
                            new JcaContentSignerBuilder("SHA256WithRSA")
                                .setProvider(provider)
                                .build(keys.getPrivate())));
        } catch (CertificateException | OperatorCreationException e) {
            throw new IllegalStateException(e);
        }
    }
   
    
    private static URL getHostFromCertificate(X509Certificate[] serverCertificateChain, URL existingURL) {
        try {
            URL httpsUrl = new URL(
                existingURL.getProtocol(),
                Certificates.getHostFromCertificate(serverCertificateChain),
                existingURL.getPort(),
                existingURL.getFile()
            );
            
            System.out.println("Changing base URL from " + existingURL + " into " + httpsUrl + "\n");
            
            return httpsUrl;
            
        } catch (MalformedURLException e) {
            System.out.println("Failure creating HTTPS URL");
            e.printStackTrace();
            
            System.out.println("FAILED to get CN. Using existing URL: " + existingURL);
            
            return existingURL;
        }
    }
    
    private static void enableSSLDebug() {
        System.setProperty("javax.net.debug", "ssl:handshake");
        
        System.getProperties().put("org.apache.commons.logging.simplelog.defaultlog", "debug");
        Logger.getLogger("org.htmlunit.httpclient.HtmlUnitSSLConnectionSocketFactory").setLevel(FINEST);
        Logger.getLogger("org.apache.http.conn.ssl.SSLConnectionSocketFactory").setLevel(FINEST);
        Log logger = LogFactory.getLog(org.apache.http.conn.ssl.SSLConnectionSocketFactory.class);
        ((Jdk14Logger) logger).getLogger().setLevel(FINEST);
        logger = LogFactory.getLog(org.htmlunit.httpclient.HtmlUnitSSLConnectionSocketFactory.class);
        ((Jdk14Logger) logger).getLogger().setLevel(FINEST);
        Logger.getGlobal().getParent().getHandlers()[0].setLevel(FINEST);
    }
}
