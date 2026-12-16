/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.rest.resource;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.inject.Named;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.domain.*;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.util.StringUtil;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import io.swagger.annotations.ResponseHeader;
import net.glxn.qrgen.core.image.ImageType;
import net.glxn.qrgen.javase.QRCode;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.util.CryptoUtil;

import javax.servlet.http.HttpServletRequest;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.StreamingOutput;
import java.io.*;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLDecoder;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * <p>A resource used for returning the QR-code for the requested configuration.</p>
 *
 * @author isv
 */
@Api(tags = {"QR-code"})
@Singleton
@Path("/public/qr")
public class QRCodeResource {

    private static final Logger logger = LoggerFactory.getLogger(QRCodeResource.class);

    static final int QR_DEFAULT_SIZE = 250;
    static final int QR_MIN_SIZE = 64;
    static final int QR_MAX_SIZE = 1024;

    /**
     * A configuration's Extra QR parameters as members for the QR's JSON object, each followed by a comma. They are
     * stored as one JSON object; the members without the braces, as the legacy console wrote them, are taken too.
     */
    static String qrParametersMembers(String qrParameters) {
        String members = qrParameters == null ? "" : trimLikeTheConsole(qrParameters);
        if (members.startsWith("{") && members.endsWith("}")) {
            // Inside the braces only JSON's own spaces come off, as when the console parses the object.
            members = members.substring(1, members.length() - 1).trim();
        }
        if (members.isEmpty()) {
            return "";
        }
        return members.endsWith(",") ? members + "\n" : members + ",\n";
    }

    /**
     * Without the spaces at both ends that the console's own reading (String.prototype.trim) leaves out, and the
     * control characters String.trim() always left out here.
     */
    private static String trimLikeTheConsole(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isEdgeSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isEdgeSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    /** Up to U+0020, the space, line and paragraph separators (U+00A0, U+2028, U+3000 and the like) and U+FEFF. */
    private static boolean isEdgeSpace(char c) {
        return c <= ' ' || Character.isSpaceChar(c) || c == '\uFEFF';
    }

    /** The requested image size (pixels per side), clamped to a fixed range; the default when absent. */
    static int qrImageSize(Integer requested) {
        if (requested == null) {
            return QR_DEFAULT_SIZE;
        }
        return Math.max(QR_MIN_SIZE, Math.min(QR_MAX_SIZE, requested));
    }

    private UnsecureDAO unsecureDAO;
    private CustomerDAO customerDAO;

    private String filesDirectory;
    private String baseUrlForQrCode;

    /**
     * <p>A constructor required by Swagger.</p>
     */
    public QRCodeResource() {
    }

    /**
     * <p>Constructs new <code>QRCodeResource</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public QRCodeResource(UnsecureDAO unsecureDAO,
                          CustomerDAO customerDAO,
                          @Named("files.directory") String filesDirectory,
                          @Named("base.url") String baseUrl) throws MalformedURLException {
        this.unsecureDAO = unsecureDAO;
        this.customerDAO = customerDAO;
        this.filesDirectory = filesDirectory;
        final URL url = new URL(baseUrl);
        final int port = url.getPort();
        this.baseUrlForQrCode = url.getProtocol() + "://" + url.getHost() + (port != -1 ? ":" + port : "");
    }

    /**
     * <p>Gets the QR code image for the specified configuration.</p>
     *
     * @param id a QR code key referencing the configuration.
     * @return a response to client providing the QR code image.
     */
    // =================================================================================================================
    @ApiOperation(
            value = "Get a JSON",
            notes = "Gets the JSON for the specified configuration.",
            responseHeaders = {@ResponseHeader(name = "Content-Type")}
    )
    @ApiResponses({
            @ApiResponse(code = 500, message = "Internal server error"),
    })
    @GET
    @Path("/json/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public javax.ws.rs.core.Response generateJSON(@PathParam("id") @ApiParam("Configuration ID") String id,
                                                    @QueryParam("deviceId") @ApiParam("A device ID") String deviceID,
                                                    @QueryParam("create") @ApiParam("Create on demand") String createOnDemand,
                                                    @QueryParam("useId") @ApiParam("Which parameter to use as a device ID") String useId,
                                                    @QueryParam("group") @ApiParam("Groups to assign when creating a device") List<String> groups,
                                                    @Context HttpServletRequest req) {
        // Never the key itself: it fetches the QR, which holds the Wi-Fi password
        logger.info("Generating JSON for configuration key {}", CryptoUtil.logFingerprint(id));
        try {
            Configuration configuration = this.unsecureDAO.getLegacyConfigurationByQRCodeKey(id);
            if (configuration != null) {
                String miscExtrasEntry = "";
                if (configuration.getAdminExtras() != null) {
                    miscExtrasEntry = configuration.getAdminExtras().trim();
                    if (!miscExtrasEntry.equals("")) {
                        miscExtrasEntry = ",\n" + miscExtrasEntry;
                    }
                }
                String res = generateExtrasBundle(
                        deviceID,
                        createOnDemand,
                        configuration,
                        groups,
                        useId,
                        req.getContextPath(),
                        miscExtrasEntry);
                return javax.ws.rs.core.Response.ok(res).build();
            } else {
                logger.error("Configuration not found for key {}", CryptoUtil.logFingerprint(id));
                return javax.ws.rs.core.Response.serverError().build();
            }

        } catch (Exception e) {
            logger.error("Unexpected error while generating the QR-code image", e);
            return javax.ws.rs.core.Response.serverError().build();
        }
    }

    /**
     * <p>Gets the QR code image for the specified configuration.</p>
     *
     * @param id a QR code key referencing the configuration.
     * @param size an optional request parameter specifying the size of the image to be generated.
     * @return a response to client providing the QR code image.
     */
    // =================================================================================================================
    @ApiOperation(
            value = "Get QR-code",
            notes = "Gets the QR code image for the specified configuration.",
            responseHeaders = {@ResponseHeader(name = "Content-Type")}
    )
    @ApiResponses({
            @ApiResponse(code = 500, message = "Internal server error"),
    })
    @GET
    @Path("/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public javax.ws.rs.core.Response generateQRCode(@PathParam("id") @ApiParam("Configuration ID") String id,
                                                    @QueryParam("size") @ApiParam("A size of the QR-code image") Integer size,
                                                    @QueryParam("deviceId") @ApiParam("A device ID") String deviceID,
                                                    @QueryParam("create") @ApiParam("Create on demand") String createOnDemand,
                                                    @QueryParam("useId") @ApiParam("Which parameter to use as a device ID") String useId,
                                                    @QueryParam("group") @ApiParam("Groups to assign when creating a device") List<String> groups,
                                                    @Context HttpServletRequest req) {
        logger.info("Generating QR-code image for configuration key {}", CryptoUtil.logFingerprint(id));
        try {
            Configuration configuration = this.unsecureDAO.getLegacyConfigurationByQRCodeKey(id);
            if (configuration != null) {
                Integer mainAppId = configuration.getMainAppId();
                if (mainAppId != null) {
                    ApplicationVersion appVersion = this.unsecureDAO.findApplicationVersionById(mainAppId);
                    if (appVersion != null && !StringUtil.isEmpty(appVersion.getUrl())) {
                        // URL can be overridden to simplify enrollment in closed networks
                        String url = !StringUtil.isEmpty(configuration.getLauncherUrl()) ? configuration.getLauncherUrl() : appVersion.getUrl();
                        final String apkUrl = url.replace(" ", "%20");
                        final String sha256;
                        if (appVersion.getApkHash() == null) {
                            // Here we keep the original URL to be able to access the file locally
                            try {
                                sha256 = calculateApkHash(appVersion.getUrl(), baseUrlForQrCode, filesDirectory);
                            } catch (ApkChecksumUnavailableException e) {
                                // Android requires a package (or signature) checksum next to the download
                                // location; a remote APK is never downloaded here just to compute it.
                                logger.warn("Configuration {}: no checksum for the main app version {} ({}); host the APK "
                                        + "on this server to generate a provisioning QR", configuration.getId(),
                                        appVersion.getId(), e.getMessage());
                                return javax.ws.rs.core.Response.status(javax.ws.rs.core.Response.Status.CONFLICT)
                                        .type(MediaType.TEXT_PLAIN)
                                        .entity("The main app APK is not hosted on this server, so its checksum is unknown. "
                                                + "Upload the APK to MDMesh to generate a provisioning QR code.")
                                        .build();
                            }
                            this.unsecureDAO.saveApkFileHash(appVersion.getId(), sha256);
                        } else {
                            sha256 = appVersion.getApkHash();
                        }

                        Application appMain = this.unsecureDAO.findApplicationById(appVersion.getApplicationId());

                        String wifiSsidEntry = "";
                        if (configuration.getWifiSSID() != null && !configuration.getWifiSSID().trim().isEmpty()) {
                            String wifiSecurityType = configuration.getWifiSecurityType();
                            if (wifiSecurityType == null || wifiSecurityType.isEmpty()) {
                                wifiSecurityType = "WPA";   // De-facto standard
                            }
                            wifiSsidEntry = "\"android.app.extra.PROVISIONING_WIFI_SSID\":" + JSONObject.quote(configuration.getWifiSSID().trim()) + ",\n" +
                                            "\"android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE\":\"" + wifiSecurityType + "\",\n";
                        }

                        String wifiPasswordEntry = "";
                        if (configuration.getWifiPassword() != null && !configuration.getWifiPassword().trim().isEmpty()) {
                            wifiPasswordEntry = "\"android.app.extra.PROVISIONING_WIFI_PASSWORD\":" + JSONObject.quote(configuration.getWifiPassword().trim()) + ",\n";
                        }

                        String mobileEnrollmentEntry = "";
                        if (configuration.isMobileEnrollment()) {
                            mobileEnrollmentEntry = "\"android.app.extra.PROVISIONING_USE_MOBILE_DATA\":true,\n";
                        }

                        String miscQrParametersEntry = qrParametersMembers(configuration.getQrParameters());

                        String miscExtrasEntry = "";
                        if (configuration.getAdminExtras() != null) {
                            miscExtrasEntry = configuration.getAdminExtras().trim();
                            if (!miscExtrasEntry.equals("")) {
                                miscExtrasEntry = ",\n" + miscExtrasEntry;
                            }
                        }

                        StringBuffer sb = new StringBuffer("{\n" +
                                "\"android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME\":\"" + appMain.getPkg() +"/" + configuration.getEventReceivingComponent() + "\",\n" +
                                "\"android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION\":" + JSONObject.quote(apkUrl) + ",\n" +
                                "\"android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM\":\"" + sha256 + "\",\n" +
                                wifiSsidEntry + wifiPasswordEntry + mobileEnrollmentEntry +
                                "\"android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED\":true,\n");
                        if (!configuration.isEncryptDevice()) {
                            sb.append("\"android.app.extra.PROVISIONING_SKIP_ENCRYPTION\":true,\n");
                        }
                        sb.append(miscQrParametersEntry +
                                "\"android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE\": " +
                                generateExtrasBundle(
                                        deviceID,
                                        createOnDemand,
                                        configuration,
                                        groups,
                                        useId,
                                        req.getContextPath(),
                                        miscExtrasEntry) +
                                "}\n");
                        final String s = sb.toString();

                        // Not the text itself: it holds the Wi-Fi password, the QR parameters and admin extras
                        logger.info("QR code generated for configuration {}", configuration.getId());

                        return javax.ws.rs.core.Response.ok( (StreamingOutput) output -> {
                            int imageSize = qrImageSize(size);
                            try {
                                QRCode.from(s).withCharset("UTF-8").to(ImageType.PNG).withSize(imageSize, imageSize).writeTo(output);
                                output.flush();
                            } catch ( Exception e ) { e.printStackTrace(); }
                        } )
                                .header("Cache-Control", "no-cache")
                                .header( "Content-Type", "image/png" ).build();

                    } else {
                        logger.info("Main app for configuration {} does not have URL set", configuration.getId());
                    }
                } else {
                    logger.info("Configuration {} does not have a main app set", configuration.getId());
                }
            } else {
                logger.info("Configuration not found for QR-code key {}", CryptoUtil.logFingerprint(id));
            }

            return javax.ws.rs.core.Response.ok().build();

        } catch (Exception e) {
            logger.error("Unexpected error while generating the QR-code image", e);
            return javax.ws.rs.core.Response.serverError().build();
        }
    }

    /** The package checksum cannot be derived from a file this server serves. */
    static final class ApkChecksumUnavailableException extends Exception {
        ApkChecksumUnavailableException(String message) {
            super(message);
        }
    }

    /**
     * <p>SHA-256 (base64) of the APK at {@code apkUrl}, for PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM. Only an APK
     * this server hosts under {@code <base>/files/} is hashed, read from files.directory exactly as /files/* would
     * serve it (same decoding and containment). A remote URL is never fetched server-side.</p>
     *
     * @throws ApkChecksumUnavailableException if the URL is not one of this server's /files/ URLs.
     * @throws FileNotFoundException if it does not name a servable file inside files.directory.
     */
    static String calculateApkHash(String apkUrl, String baseUrlForQrCode, String filesDirectory)
            throws NoSuchAlgorithmException, IOException, ApkChecksumUnavailableException {
        if (apkUrl == null || !apkUrl.startsWith(baseUrlForQrCode + "/files/")) {
            throw new ApkChecksumUnavailableException("The APK is not hosted on this server: " + apkUrl);
        }
        logger.info("Digesting the application file: {}", apkUrl);

        File file = DownloadFilesServlet.resolveRequestedFile(new File(filesDirectory), new URL(apkUrl).getPath());
        if (file == null) {
            throw new FileNotFoundException("Not a file under files.directory: " + apkUrl);
        }
        final String sha256;
        try (InputStream input = new FileInputStream(file)) {
            sha256 = CryptoUtil.getBase64String(CryptoUtil.sha256(input));
        }

        logger.info("Finished digesting the application file: {}. Hash: {}", apkUrl, sha256);
        return sha256;
    }

    private String generateExtrasBundle(String deviceID, String createOnDemand, Configuration configuration,
                                        List<String> groups, String useId, String contextPath, String miscExtras) {

        if (contextPath.startsWith("/")) {
            contextPath = contextPath.substring(1);
        }

        String deviceIdEntry = "";
        if (deviceID != null && !deviceID.trim().isEmpty()) {
            deviceID = deviceID.trim();
            deviceIdEntry = "\"com.hmdm.DEVICE_ID\":" + JSONObject.quote(deviceID) + ",";
        }


        String configurationEntry = "";
        String customerEntry = "";
        if (createOnDemand != null && createOnDemand.equals("1")) {
            configurationEntry = "\"com.hmdm.CONFIG\":\"" + configuration.getQrCodeKey() + "\",\n";

            if (!unsecureDAO.isSingleCustomer()) {
                Customer customer = customerDAO.findById(configuration.getCustomerId());
                customerEntry = "\"com.hmdm.CUSTOMER\":" + JSONObject.quote(customer.getName()) + ",\n";
            }
        }

        String groupEntry = "";
        if (groups != null && groups.size() > 0) {
            groupEntry = "\"com.hmdm.GROUP\":" + JSONObject.quote(String.join(",", groups)) + ",\n";
        }

        String useIdEntry = "";
        if (useId != null) {
            useIdEntry = "\"com.hmdm.DEVICE_ID_USE\":" + JSONObject.quote(useId) + ",\n";
        }


        String bundle = "{" +
                deviceIdEntry +
                configurationEntry +
                customerEntry +
                useIdEntry +
                groupEntry +
                "\"com.hmdm.BASE_URL\":\"" + this.baseUrlForQrCode + "\",\n" +
                "\"com.hmdm.SERVER_PROJECT\":\"" + contextPath + "\"" +
                miscExtras +
                "}\n";
        return bundle;
    }

}
