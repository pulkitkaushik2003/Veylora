package com.example.veylora.Service;

import com.example.veylora.Model.CallLog;
import com.example.veylora.Model.Campaign;
import com.example.veylora.Model.CampaignRecipient;
import com.example.veylora.Model.DeviceTask;
import com.example.veylora.Model.SmsMessage;
import com.example.veylora.Model.User;
import com.example.veylora.Model.UserExotelSettings;
import com.example.veylora.Repository.CampaignRecipientRepository;
import com.example.veylora.Repository.UserExotelSettingsRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExotelVerificationTests {

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private ExotelClient startMockExotel(MockHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            ResponseData res = handler.handle(exchange.getRequestMethod(), exchange.getRequestURI().toString(), auth, body);
            byte[] bytes = res.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(res.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new ExotelClient(HttpClient.newHttpClient(), base);
    }

    @Test
    void exotelClientHandlesSmsCallStatusAndErrors() throws Exception {
        AtomicReference<String> lastPath = new AtomicReference<>();
        AtomicReference<String> lastAuth = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();

        ExotelClient client = startMockExotel((method, path, auth, body) -> {
            lastPath.set(method + " " + path);
            lastAuth.set(auth);
            lastBody.set(body);

            if (path.endsWith("/Calls.json?PageSize=1")) {
                if (auth != null && auth.contains("YmFk")) {
                    return new ResponseData(401, "{\"RestException\":{\"Message\":\"Invalid credentials\"}}");
                }
                if (path.contains("/missing/")) {
                    return new ResponseData(404, "{\"RestException\":{\"Message\":\"Account not found\"}}");
                }
                return new ResponseData(200, "{\"Calls\":[]}");
            }
            if (path.endsWith("/Sms/send.json")) {
                return new ResponseData(200, "{\"SMSMessage\":{\"Sid\":\"sms-sid-123\"}}");
            }
            if (path.endsWith("/Calls/connect.json")) {
                return new ResponseData(200, "{\"Call\":{\"Sid\":\"call-sid-456\"}}");
            }
            if (path.endsWith("/SMS/Messages/sms-sid-123.json")) {
                return new ResponseData(200, "{\"SMSMessage\":{\"Status\":\"failed-dnd\",\"DetailedStatus\":\"FAILED_DND\"}}");
            }
            if (path.endsWith("/Calls/call-sid-456.json")) {
                return new ResponseData(200, "{\"Call\":{\"Status\":\"Completed\",\"ConversationDuration\":42}}");
            }
            return new ResponseData(400, "{\"RestException\":{\"Message\":\"Bad request\"}}");
        });

        ExotelClient.Creds creds = new ExotelClient.Creds(
                "myacc1", "key123", "tok456", "api.in.exotel.com",
                "0801234567", "VEYLOR", "120111111111111", "98765");

        client.verify(creds);
        assertThat(lastPath.get()).isEqualTo("GET /v1/Accounts/myacc1/Calls.json?PageSize=1");
        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString("key123:tok456".getBytes(StandardCharsets.UTF_8));
        assertThat(lastAuth.get()).isEqualTo(expectedAuth);

        String smsSid = client.sendSms(creds, "+919876543210", "Hello user", "1107160000000012345", "custom-1");
        assertThat(smsSid).isEqualTo("sms-sid-123");
        Map<String, String> smsForm = parseForm(lastBody.get());
        assertThat(smsForm).containsEntry("From", "VEYLOR")
                .containsEntry("To", "+919876543210")
                .containsEntry("Body", "Hello user")
                .containsEntry("SmsType", "transactional")
                .containsEntry("DltEntityId", "120111111111111")
                .containsEntry("DltTemplateId", "1107160000000012345")
                .containsEntry("CustomField", "custom-1");

        String callSid = client.connectCall(creds, "+919876543210", "98765", "custom-2");
        assertThat(callSid).isEqualTo("call-sid-456");
        Map<String, String> callForm = parseForm(lastBody.get());
        assertThat(callForm).containsEntry("From", "+919876543210")
                .containsEntry("CallerId", "0801234567")
                .containsEntry("CallType", "trans")
                .containsEntry("Url", "http://my.in.exotel.com/myacc1/exoml/start_voice/98765")
                .containsEntry("CustomField", "custom-2");

        ExotelClient.Creds sgCreds = new ExotelClient.Creds(
                "myacc1", "key123", "tok456", "api.exotel.com",
                "0801234567", null, null, "98765");
        client.connectCall(sgCreds, "+919876543210", "98765", null);
        assertThat(parseForm(lastBody.get()))
                .containsEntry("Url", "http://my.exotel.com/myacc1/exoml/start_voice/98765");

        ExotelClient.Status smsSt = client.smsStatus(creds, "sms-sid-123");
        assertThat(smsSt.status()).isEqualTo("failed-dnd");
        assertThat(smsSt.detail()).isEqualTo("FAILED_DND");

        ExotelClient.Status callSt = client.callStatus(creds, "call-sid-456");
        assertThat(callSt.status()).isEqualTo("completed");
        assertThat(callSt.durationSeconds()).isEqualTo(42);

        ExotelClient.Creds badKey = new ExotelClient.Creds(
                "myacc1", "bad", "tok", "api.in.exotel.com", null, null, null, null);
        assertThatThrownBy(() -> client.verify(badKey))
                .isInstanceOf(ExotelClient.AuthException.class);

        ExotelClient.Creds badSid = new ExotelClient.Creds(
                "missing", "key123", "tok456", "api.in.exotel.com", null, null, null, null);
        assertThatThrownBy(() -> client.verify(badSid))
                .isInstanceOf(ExotelClient.AuthException.class);
    }

    @Test
    void settingsServiceAcceptsAlphanumericDltSenderAndBlankSubdomain() {
        UserExotelSettingsRepository repo = mock(UserExotelSettingsRepository.class);
        ExotelClient client = mock(ExotelClient.class);
        MailCrypto crypto = new MailCrypto("1234567890abcdef");

        Map<Long, UserExotelSettings> store = new HashMap<>();
        when(repo.findByUserId(1L)).thenAnswer(inv -> Optional.ofNullable(store.get(1L)));
        when(repo.save(any(UserExotelSettings.class))).thenAnswer(inv -> {
            UserExotelSettings s = inv.getArgument(0);
            store.put(s.getUserId(), s);
            return s;
        });

        UserExotelSettingsService service = new UserExotelSettingsService(
                repo, crypto, client, "envsid", "envkey", "envtok", "", "0809999999", "VEYLOR", "", "");

        // Default credentials from env fall back to api.in.exotel.com when EXOTEL_SUBDOMAIN is blank
        ExotelClient.Creds envResolved = service.resolve(99L);
        assertThat(envResolved).isNotNull();
        assertThat(envResolved.subdomain()).isEqualTo("api.in.exotel.com");
        assertThat(envResolved.smsSender()).isEqualTo("VEYLOR");

        // Saving user settings with alphanumeric DLT sender ID works
        UserExotelSettingsService.View saved = service.save(1L, new UserExotelSettingsService.SaveRequest(
                "sid1", "key1", "secret-tok", "https://api.in.exotel.com/", "0801111222", "VEYLOR", "1234567890123", "55555"));
        assertThat(saved.custom()).isTrue();
        assertThat(saved.subdomain()).isEqualTo("api.in.exotel.com");
        assertThat(saved.smsFrom()).isEqualTo("VEYLOR");
        verify(client).verify(any(ExotelClient.Creds.class));

        // Rejects non-exotel host
        assertThatThrownBy(() -> service.save(1L, new UserExotelSettingsService.SaveRequest(
                "sid1", "key1", "secret-tok", "evil.example.com", null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void campaignServiceReconcilesDndAndTerminalStatesProperly() {
        ExotelClient client = mock(ExotelClient.class);
        UserExotelSettingsService settings = mock(UserExotelSettingsService.class);
        CampaignRecipientRepository recipientRepo = mock(CampaignRecipientRepository.class);
        SmsMessageService smsService = mock(SmsMessageService.class);
        CallLogService callLogService = mock(CallLogService.class);
        List<TaskFinishedEvent> published = new ArrayList<>();
        ApplicationEventPublisher events = e -> published.add((TaskFinishedEvent) e);

        ExotelCampaignService campaignService = new ExotelCampaignService(
                client, settings, recipientRepo, smsService, callLogService, events);

        ExotelClient.Creds creds = new ExotelClient.Creds(
                "sid1", "key1", "tok1", "api.in.exotel.com", "080111", "VEYLOR", "ent1", "12345");
        when(settings.resolve(1L)).thenReturn(creds);

        User user = new User();
        user.setId(1L);

        // 1) SMS dispatch + reconcile failed-dnd (must be non-retryable)
        Campaign smsCampaign = new Campaign();
        smsCampaign.setId(10L);
        smsCampaign.setUser(user);
        smsCampaign.setType(Campaign.CampaignType.SMS);
        smsCampaign.setProvider("EXOTEL");
        smsCampaign.setMessageBody("Hi {{name}}");
        smsCampaign.setDltTemplateId("1107160000000012345678901234567890123"); // > 30 chars

        CampaignRecipient smsRec = new CampaignRecipient();
        smsRec.setCampaign(smsCampaign);
        smsRec.setName("Rahul");
        smsRec.setPhoneNumber("+919876543210");
        smsRec.setStatus(CampaignRecipient.RecipientStatus.PENDING);

        SmsMessage smsRecord = new SmsMessage();
        smsRecord.setId(77L);
        when(recipientRepo.findDue(eq(10L), eq(CampaignRecipient.RecipientStatus.PENDING), any(), any()))
                .thenReturn(List.of(smsRec));
        when(smsService.createSms(eq(1L), eq("+919876543210"), eq("Hi Rahul"), any(), eq(null)))
                .thenReturn(smsRecord);
        when(smsService.getMessage(1L, 77L)).thenReturn(smsRecord);
        when(client.sendSms(eq(creds), eq("+919876543210"), eq("Hi Rahul"), any(), any()))
                .thenReturn("exo-sms-1");

        campaignService.dispatch(smsCampaign, 1L, 5, LocalDateTime.now());
        assertThat(smsRec.getStatus()).isEqualTo(CampaignRecipient.RecipientStatus.IN_PROGRESS);
        assertThat(smsRec.getProviderSid()).isEqualTo("exo-sms-1");

        when(recipientRepo.findById(any())).thenReturn(Optional.of(smsRec));
        when(client.smsStatus(creds, "exo-sms-1"))
                .thenReturn(new ExotelClient.Status("failed-dnd", "FAILED_DND", null));

        campaignService.reconcileOne(1L);
        assertThat(published).hasSize(1);
        assertThat(published.get(0).success()).isFalse();
        assertThat(published.get(0).retryable()).isFalse();
        verify(smsService).updateSmsStatus(eq(1L), eq(77L), eq(SmsMessage.SmsStatus.FAILED), any(), any());

        // 2) SMS undelivered must finish immediately instead of hanging
        published.clear();
        when(client.smsStatus(creds, "exo-sms-1"))
                .thenReturn(new ExotelClient.Status("undelivered", "CARRIER_REJECTED", null));
        campaignService.reconcileOne(1L);
        assertThat(published).hasSize(1);
        assertThat(published.get(0).success()).isFalse();
        assertThat(published.get(0).retryable()).isTrue();

        // 3) CALL completed updates CallLog and emits COMPLETED outcome
        published.clear();
        Campaign callCampaign = new Campaign();
        callCampaign.setId(20L);
        callCampaign.setUser(user);
        callCampaign.setType(Campaign.CampaignType.CALL);
        callCampaign.setProvider("EXOTEL");
        CampaignRecipient callRec = new CampaignRecipient();
        callRec.setCampaign(callCampaign);
        callRec.setPhoneNumber("+919876543210");
        callRec.setStatus(CampaignRecipient.RecipientStatus.IN_PROGRESS);
        callRec.setProviderSid("exo-call-1");
        callRec.setHistoryId(88L);
        when(recipientRepo.findById(2L)).thenReturn(Optional.of(callRec));
        when(client.callStatus(creds, "exo-call-1"))
                .thenReturn(new ExotelClient.Status("completed", null, 35));

        campaignService.reconcileOne(2L);
        assertThat(published).hasSize(1);
        assertThat(published.get(0).success()).isTrue();
        assertThat(published.get(0).type()).isEqualTo(DeviceTask.TaskType.CALL);
        assertThat(published.get(0).callOutcome()).isEqualTo("COMPLETED");
        verify(callLogService).updateCallStatus(1L, 88L, CallLog.CallStatus.COMPLETED, 35);
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isBlank()) return map;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            String k = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
            String v = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
            map.put(k, v);
        }
        return map;
    }

    @FunctionalInterface
    interface MockHandler {
        ResponseData handle(String method, String path, String auth, String body);
    }

    record ResponseData(int status, String body) {}
}
