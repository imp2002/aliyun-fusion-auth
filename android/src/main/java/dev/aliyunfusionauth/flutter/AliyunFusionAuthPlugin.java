package dev.aliyunfusionauth.flutter;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.content.res.AppCompatResources;

import com.alicom.fusion.auth.AlicomFusionAuthCallBack;
import com.alicom.fusion.auth.AlicomFusionAuthUICallBack;
import com.alicom.fusion.auth.AlicomFusionBusiness;
import com.alicom.fusion.auth.AlicomFusionLog;
import com.alicom.fusion.auth.HalfWayVerifyResult;
import com.alicom.fusion.auth.config.AlicomFusionSceneUtil;
import com.alicom.fusion.auth.error.AlicomFusionEvent;
import com.alicom.fusion.auth.numberauth.FusionNumberAuthModel;
import com.alicom.fusion.auth.smsauth.AlicomFusionInputView;
import com.alicom.fusion.auth.smsauth.AlicomFusionVerifyCodeView;
import com.alicom.fusion.auth.token.AlicomFusionAuthToken;
import com.alicom.fusion.auth.upsms.AlicomFusionUpSMSView;
import com.mobile.auth.gatewayauth.AuthRegisterXmlConfig;
import com.mobile.auth.gatewayauth.AuthUIControlClickListener;
import com.mobile.auth.gatewayauth.Constant;
import com.mobile.auth.gatewayauth.PhoneNumberAuthHelper;
import com.mobile.auth.gatewayauth.PreLoginResultListener;
import com.mobile.auth.gatewayauth.TokenResultListener;
import com.mobile.auth.gatewayauth.ui.AbstractPnsViewDelegate;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.net.URI;
import java.net.URISyntaxException;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.embedding.engine.plugins.activity.ActivityAware;
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

/** A short-lived SDK session; only the server can turn its proof into a login. */
public final class AliyunFusionAuthPlugin
        implements FlutterPlugin, MethodChannel.MethodCallHandler, ActivityAware {
    private static final long AUTH_TIMEOUT_MS = 45_000;
    private static final long SESSION_TIMEOUT_MS = 290_000;
    // The vendor SDK keeps process-wide state, including the current scene.
    // Flutter engines must not initialize independent concurrent SDK sessions.
    private static Session activeSession;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MethodChannel channel;
    private Context context;
    private Activity activity;
    private Session session;

    private static final class Session {
        final MethodChannel.Result result;
        final String sceneId;
        String phoneNumber;
        final String appName;
        final String greeting;
        final String termsTitle;
        final String termsUrl;
        final String privacyTitle;
        final String privacyUrl;
        final String alternateLoginLabel;
        final String phoneInputLabel;
        final String emailLoginLabel;
        AlicomFusionBusiness business;
        Runnable authTimeout;
        Runnable sessionTimeout;
        Runnable sdkReadyCheck;
        boolean sceneStarted;
        boolean switchingNumber;
        boolean appSms;
        boolean startWithSms;
        boolean allowSmsFallback = true;
        Boolean darkMode;
        boolean retainNumberPage;
        boolean numberPageRetained;
        View loadingShield;
        View loadingButton;
        View vendorLoginButton;
        boolean originalReplied;
        boolean smsReady;
        boolean smsHandoffScheduled;
        boolean smsBackgrounded;
        String stageRequestId;
        String smsSessionId;
        String smsOperation;
        String smsRequestedPhone;
        String smsSentPhone;
        AlicomFusionVerifyCodeView smsView;
        Activity smsActivity;
        Application.ActivityLifecycleCallbacks smsLifecycleCallbacks;
        MethodChannel.Result smsReply;
        Runnable smsTimeout;

        Session(MethodChannel.Result result, String sceneId, String phoneNumber, String appName,
                String termsTitle, String termsUrl, String privacyTitle, String privacyUrl,
                String alternateLoginLabel, String phoneInputLabel, String emailLoginLabel,
                String greeting) {
            this.result = result;
            this.sceneId = sceneId;
            this.phoneNumber = phoneNumber;
            this.appName = appName;
            this.termsTitle = termsTitle;
            this.termsUrl = termsUrl;
            this.privacyTitle = privacyTitle;
            this.privacyUrl = privacyUrl;
            this.alternateLoginLabel = alternateLoginLabel;
            this.phoneInputLabel = phoneInputLabel;
            this.emailLoginLabel = emailLoginLabel;
            this.greeting = greeting;
        }
    }

    @Override
    public void onAttachedToEngine(FlutterPluginBinding binding) {
        context = binding.getApplicationContext();
        channel = new MethodChannel(binding.getBinaryMessenger(), "aliyun_fusion_auth");
        channel.setMethodCallHandler(this);
        // SDK construction and initialization intentionally happen only in authenticate.
    }

    @Override
    public void onMethodCall(MethodCall call, MethodChannel.Result result) {
        if ("authenticate".equals(call.method)) {
            authenticate(call, result);
        } else if ("probeHeadless".equals(call.method)) {
            probeHeadless(call, result);
        } else if ("capabilities".equals(call.method)) {
            Map<String, Object> capabilities = new HashMap<>();
            // The bundled AAR currently exposes Activity presentation only.
            capabilities.put("flutterHosted", false);
            capabilities.put("reason", "vendor_view_api_unavailable");
            result.success(capabilities);
        } else if ("cancel".equals(call.method)) {
            fail(session, "cancelled", "已取消手机号认证", null);
            result.success(null);
        } else if ("sendSmsCode".equals(call.method) || "submitSmsCode".equals(call.method)) {
            handleSmsCommand(call, result);
        } else {
            result.notImplemented();
        }
    }

    /**
     * Probes the vendor pre-login API without starting the fusion scene. This
     * is intentionally diagnostic: it never returns a carrier token or proof
     * and never changes the production authenticate path.
     */
    private void probeHeadless(MethodCall call, MethodChannel.Result result) {
        if (activity == null || activity.isFinishing()) {
            result.error("no_activity", "Android Activity is unavailable", null);
            return;
        }
        final long timeoutMs =
                Math.max(5_000L, Math.min(60_000L, number(call.argument("timeoutMs"), 15_000L)));
        final Map<String, Object> response = new HashMap<>();
        response.put("startedActivity", false);
        response.put("returnedCarrierToken", false);
        response.put("returnedFusionProof", false);
        response.put("method", "accelerateLoginPage");
        final boolean[] replied = {false};
        Runnable timeout = () -> {
            if (replied[0])
                return;
            replied[0] = true;
            response.put("supported", false);
            response.put("reason", "prelogin_timeout");
            result.success(response);
        };
        main.postDelayed(timeout, timeoutMs);
        try {
            final PhoneNumberAuthHelper helper = PhoneNumberAuthHelper.getInstance(
                    activity.getApplicationContext(), new TokenResultListener() {
                        @Override
                        public void onTokenSuccess(String token) {
                            if (replied[0])
                                return;
                            replied[0] = true;
                            main.removeCallbacks(timeout);
                            response.put("returnedCarrierToken", token != null && !token.isEmpty());
                            response.put("supported", false);
                            response.put("reason", "unexpected_auth_callback");
                            result.success(response);
                        }

                        @Override
                        public void onTokenFailed(String code) {
                            if (replied[0])
                                return;
                            replied[0] = true;
                            main.removeCallbacks(timeout);
                            response.put("supported", false);
                            response.put("reason", "auth_callback_failed");
                            result.success(response);
                        }
                    });
            helper.accelerateLoginPage(
                    PhoneNumberAuthHelper.SERVICE_TYPE_LOGIN, new PreLoginResultListener() {
                        @Override
                        public void onTokenSuccess(String token) {
                            if (replied[0])
                                return;
                            replied[0] = true;
                            main.removeCallbacks(timeout);
                            response.put("returnedCarrierToken", token != null && !token.isEmpty());
                            response.put("supported", false);
                            response.put("reason", "prelogin_only");
                            result.success(response);
                        }

                        @Override
                        public void onTokenFailed(String code, String message) {
                            if (replied[0])
                                return;
                            replied[0] = true;
                            main.removeCallbacks(timeout);
                            response.put("supported", false);
                            response.put("reason", "prelogin_failed");
                            result.success(response);
                        }
                    });
        } catch (Throwable error) {
            if (replied[0])
                return;
            replied[0] = true;
            main.removeCallbacks(timeout);
            response.put("supported", false);
            response.put("reason", "prelogin_exception");
            result.success(response);
        }
    }

    private void authenticate(MethodCall call, MethodChannel.Result result) {
        if (session != null || activeSession != null) {
            result.error("busy", "手机号认证正在进行中", null);
            return;
        }
        String presentation = argument(call, "presentation");
        if ("flutterHosted".equals(presentation)) {
            result.error("unsupported_hosted_mode",
                    "当前 Android 融合认证 SDK 未提供可嵌入 Flutter 的授权视图", null);
            return;
        }
        boolean nativeConsent = Boolean.TRUE.equals(call.argument("deferConsentToNative"))
                && "100001".equals(argument(call, "sceneId"));
        if (!Boolean.TRUE.equals(call.argument("privacyAccepted")) && !nativeConsent) {
            result.error("privacy_not_accepted", "请先阅读并勾选同意下方协议", null);
            return;
        }
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            result.error("no_activity", "当前页面无法发起手机号认证，请重试", null);
            return;
        }
        String authToken = argument(call, "authToken");
        String schemeCode = argument(call, "schemeCode");
        String sceneId = argument(call, "sceneId");
        String phoneNumber = argument(call, "phoneNumber");
        String appName = argument(call, "appName");
        String greeting = argument(call, "greeting");
        String termsTitle = argument(call, "termsTitle");
        String termsUrl = argument(call, "termsUrl");
        String privacyTitle = argument(call, "privacyTitle");
        String privacyUrl = argument(call, "privacyUrl");
        Object alternateLoginValue = call.argument("alternateLoginLabel");
        String alternateLoginLabel = argument(call, "alternateLoginLabel");
        Object phoneInputValue = call.argument("phoneInputLabel");
        String phoneInputLabel = argument(call, "phoneInputLabel");
        Object emailLoginValue = call.argument("emailLoginLabel");
        String emailLoginLabel = argument(call, "emailLoginLabel");
        Object allowSmsFallbackValue = call.argument("allowSmsFallback");
        boolean allowSmsFallback = !Boolean.FALSE.equals(allowSmsFallbackValue);
        Object darkModeValue = call.argument("darkMode");
        Boolean darkMode = darkModeValue instanceof Boolean ? (Boolean) darkModeValue : null;
        Object retainValue = call.argument("retainNumberPage");
        boolean retainNumberPage = Boolean.TRUE.equals(retainValue);
        if (authToken.isEmpty() || schemeCode.isEmpty() || appName.isEmpty() || termsTitle.isEmpty()
                || privacyTitle.isEmpty() || !isHttpsUrl(termsUrl) || !isHttpsUrl(privacyUrl)
                || (alternateLoginValue != null
                        && (!(alternateLoginValue instanceof String)
                                || alternateLoginLabel.isEmpty()))
                || (allowSmsFallbackValue != null && !(allowSmsFallbackValue instanceof Boolean))
                || (darkModeValue != null && !(darkModeValue instanceof Boolean))
                || (retainValue != null && !(retainValue instanceof Boolean))
                || (retainNumberPage && !"100001".equals(sceneId))
                || (Boolean.TRUE.equals(call.argument("appSms"))
                        && !("100001".equals(sceneId) || "100003".equals(sceneId)))
                || (Boolean.TRUE.equals(call.argument("startWithSms"))
                        && !Boolean.TRUE.equals(call.argument("appSms")))
                || (!allowSmsFallback
                        && (Boolean.TRUE.equals(call.argument("startWithSms"))
                                || !phoneInputLabel.isEmpty()))
                || !("100001".equals(sceneId) || "100003".equals(sceneId))
                || (phoneInputValue != null
                        && (!(phoneInputValue instanceof String) || phoneInputLabel.isEmpty()
                                || !"100001".equals(sceneId)))
                || (emailLoginValue != null
                        && (!(emailLoginValue instanceof String) || emailLoginLabel.isEmpty()
                                || !"100001".equals(sceneId)))
                || ("100003".equals(sceneId) && !phoneNumber.matches("1[3-9][0-9]{9}"))) {
            result.error("invalid_arguments", "手机号认证参数不完整，请重新发起认证", null);
            return;
        }
        Session current = new Session(result, sceneId, phoneNumber, appName, termsTitle, termsUrl,
                privacyTitle, privacyUrl, alternateLoginLabel, phoneInputLabel, emailLoginLabel,
                greeting);
        current.appSms = Boolean.TRUE.equals(call.argument("appSms"))
                && ("100001".equals(sceneId) || "100003".equals(sceneId));
        current.startWithSms = current.appSms && Boolean.TRUE.equals(call.argument("startWithSms"));
        current.allowSmsFallback = allowSmsFallback;
        current.darkMode = darkMode;
        current.retainNumberPage = retainNumberPage;
        current.stageRequestId = argument(call, "stageRequestId");
        session = current;
        activeSession = current;
        current.authTimeout = () -> fail(current, "timeout", "手机号认证初始化超时，请重试", null);
        current.sessionTimeout = () -> fail(current, "timeout", "手机号认证已超时，请重试", null);
        main.postDelayed(current.authTimeout, AUTH_TIMEOUT_MS);
        main.postDelayed(current.sessionTimeout, SESSION_TIMEOUT_MS);
        initializeWhenReady(current, schemeCode, authToken);
    }

    private void initializeWhenReady(Session current, String schemeCode, String authToken) {
        if (session != current)
            return;
        try {
            // SDK 1.2.16's constructor spins while isHasFinish() is false. Its
            // SMS activities set this flag from onDestroy, so entering that spin
            // on the main thread immediately after cancellation can block the
            // very callback needed to finish cleanup. Observe the pinned SDK's
            // actual completion flag without blocking Android's main looper.
            // The existing auth timeout and cancel() also cover this wait.
            if (!AlicomFusionSceneUtil.getInstance().isHasFinish()) {
                current.sdkReadyCheck = () -> initializeWhenReady(current, schemeCode, authToken);
                main.postDelayed(current.sdkReadyCheck, 50);
                return;
            }
            current.sdkReadyCheck = null;
            AlicomFusionLog.setLogEnable(false);
            // Do not bundle or automatically initialize optional Umeng components.
            // Hosts that use Umeng risk nodes must supply and initialize them after
            // obtaining their own consent, as described in the SDK documentation.
            AlicomFusionBusiness.useSDKSupplyUMSDK(false, "");
            current.business = new AlicomFusionBusiness();
            AlicomFusionAuthToken token = new AlicomFusionAuthToken();
            token.setAuthToken(authToken);
            current.business.initWithToken(context, schemeCode, token);
            // initWithToken constructs the SDK's internal proxy; registering a
            // callback before initialization throws inside this SDK version.
            current.business.setAlicomFusionAuthCallBack(callback(current));
            AlicomFusionLog.setLogEnable(false);
            current.business.setProtocolAction("com.fusion.auth");
            current.business.adapterPageShape(true);
        } catch (RuntimeException | LinkageError error) {
            fail(current, "sdk_init_failed", "手机号认证初始化失败，请稍后重试", null);
        }
    }

    private AlicomFusionAuthCallBack callback(Session current) {
        return new AlicomFusionAuthCallBack() {
            @Override
            public AlicomFusionAuthToken onSDKTokenUpdate() {
                // Never block an SDK callback waiting for Dart/network. A fresh request
                // obtains a new short-lived server token and constructs a new session.
                main.post(() -> {
                    if (session == current && !current.numberPageRetained) {
                        fail(current, "token_expired", "认证凭证已过期，请重新发起认证", null);
                    }
                });
                return new AlicomFusionAuthToken();
            }

            @Override
            public void onSDKTokenAuthSuccess() {
                main.post(() -> {
                    if (session != current || current.sceneStarted)
                        return;
                    main.removeCallbacks(current.authTimeout);
                    if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                        fail(current, "cancelled", "已取消手机号认证", null);
                        return;
                    }
                    current.sceneStarted = true;
                    try {
                        current.business.startSceneWithTemplateId(
                                activity, current.sceneId, uiCallback(current));
                    } catch (RuntimeException | LinkageError error) {
                        fail(current, "sdk_start_failed", "无法打开手机号认证页面，请重试", null);
                    }
                });
            }

            @Override
            public void onSDKTokenAuthFailure(
                    AlicomFusionAuthToken token, AlicomFusionEvent event) {
                main.post(() -> {
                    if (session == current && !current.numberPageRetained) {
                        fail(current, "token_auth_failed", "认证凭证校验失败，请重新发起认证",
                                event);
                    }
                });
            }

            @Override
            public void onVerifySuccess(String token, String nodeName, AlicomFusionEvent event) {
                main.post(() -> {
                    if (session != current || current.numberPageRetained)
                        return;
                    if (current.smsReady) {
                        if ("verify".equals(current.smsOperation)) {
                            if (TextUtils.isEmpty(token))
                                smsError(current, "invalid_result", "未取得认证凭证，请重试");
                            else
                                resolveSms(current, Collections.singletonMap("verifyToken", token));
                        }
                        return;
                    }
                    if (TextUtils.isEmpty(token)) {
                        fail(current, "invalid_result", "未取得手机号认证结果，请重试", event);
                    } else if (current.retainNumberPage && "100001".equals(current.sceneId)) {
                        current.numberPageRetained = true;
                        setNumberPageAuthorizing(current, true);
                        Map<String, Object> payload = new HashMap<>();
                        payload.put("verifyToken", token);
                        payload.put("numberPageRetained", Boolean.TRUE);
                        notifyStage(current, "authorizing", () -> {
                            if (session == current && !current.originalReplied) {
                                current.originalReplied = true;
                                current.result.success(payload);
                            }
                        });
                    } else {
                        release(current);
                        if (!current.originalReplied) {
                            current.originalReplied = true;
                            current.result.success(Collections.singletonMap("verifyToken", token));
                        }
                    }
                });
            }

            @Override
            public void onHalfWayVerifySuccess(String nodeName, String token,
                    AlicomFusionEvent event, HalfWayVerifyResult result) {
                // Half-way verification belongs to the unsupported change-number scene;
                // never accept an intermediate proof as a completed authentication.
                main.post(() -> {
                    fail(current, "unsupported_scene", "当前认证场景暂不支持，请重新发起认证",
                            event);
                });
            }

            @Override
            public void onVerifyFailed(AlicomFusionEvent event, String nodeName) {
                main.post(() -> {
                    if (session != current || current.numberPageRetained)
                        return;
                    setNumberPageAuthorizing(current, false);
                    if (isCancellation(current, event)) {
                        fail(current, "cancelled", "已取消手机号认证", event);
                        return;
                    }
                    if (current.smsReady) {
                        smsError(current, "sms_failed", "短信认证失败，请稍后重试");
                        return;
                    }
                    if (!current.allowSmsFallback) {
                        fail(current, "one_click_unavailable", "本机号码一键登录暂不可用", event);
                        return;
                    }
                    // Carrier failures must advance the configured fusion flow, e.g.
                    // to SMS. Only onTemplateFinish represents an exhausted flow.
                    try {
                        current.business.continueSceneWithTemplateId(current.sceneId, false);
                    } catch (RuntimeException error) {
                        fail(current, "verification_failed", "手机号认证失败，请稍后重试", event);
                    }
                });
            }

            @Override
            public void onTemplateFinish(AlicomFusionEvent event) {
                main.post(() -> {
                    if (session != current || current.numberPageRetained)
                        return;
                    boolean cancelled = isCancellation(current, event);
                    fail(current, cancelled ? "cancelled" : "verification_failed",
                            cancelled ? "已取消手机号认证" : "手机号认证未完成，请重新发起认证",
                            event);
                });
            }

            @Override
            public void onAuthEvent(AlicomFusionEvent event) {
                // Dispatch outside the SDK event notification to avoid reentrant SDK
                // calls. Switching to another number (410009) is not cancellation.
                main.post(() -> {
                    if (session != current || event == null || current.numberPageRetained)
                        return;
                    if (current.smsReady && "send".equals(current.smsOperation)
                            && "500007".equals(event.getErrorCode())) {
                        // SDK reports success before updating its send token, and
                        // may still emit failure for a malformed response. Drain
                        // that callback turn before acknowledging the app send.
                        main.post(() -> {
                            if (session == current && "send".equals(current.smsOperation)) {
                                current.smsSentPhone = current.smsRequestedPhone;
                                resolveSms(current, null);
                            }
                        });
                    } else if ("410009".equals(event.getErrorCode())) {
                        current.switchingNumber = true;
                        if (current.appSms)
                            notifyStage(current, "smsSwitching", null);
                    } else if ("400003".equals(event.getErrorCode()) && !current.startWithSms) {
                        notifyStage(current, "numberReady", null);
                    } else if (FusionAuthEventPolicy.cancelsFromAuthEvent(event.getErrorCode(),
                                       event.getInnerCode(), current.switchingNumber)) {
                        fail(current, "cancelled", "已取消手机号认证", event);
                    }
                });
            }

            @Override
            public String onGetPhoneNumberForVerification(String nodeId, AlicomFusionEvent event) {
                return current.phoneNumber;
            }

            @Override
            public void onVerifyInterrupt(AlicomFusionEvent event) {
                // Loading, invalid input and an unchecked agreement pause a node;
                // the SDK UI remains available so the user can correct the input.
                main.post(() -> {
                    if (session != current)
                        return;
                    if (isCancellation(current, event)) {
                        fail(current, "cancelled", "已取消手机号认证", event);
                    } else if (current.smsReady && event != null
                            && !"900003".equals(event.getErrorCode())
                            && !"900004".equals(event.getErrorCode())) {
                        smsError(current, "sms_failed", "请检查手机号或验证码后重试");
                    }
                });
            }
        };
    }

    private AlicomFusionAuthUICallBack uiCallback(Session current) {
        return new AlicomFusionAuthUICallBack() {
            @Override
            public void onPhoneNumberVerifyUICustomView(
                    String templateId, String nodeId, FusionNumberAuthModel model) {
                if (session != current || context == null)
                    return;
                if (current.appSms && current.startWithSms) {
                    current.switchingNumber = true;
                    main.post(() -> {
                        if (session == current)
                            model.otherPhoneLogin();
                    });
                    return;
                }
                configureNumberPage(model, current);
            }

            @Override
            public void onSMSCodeVerifyUICustomView(String templateId, String nodeId,
                    boolean autoInput, AlicomFusionVerifyCodeView view) {
                if (current.appSms) {
                    view.getRootRl().setVisibility(View.INVISIBLE);
                    Activity smsHost = unwrapActivity(view.getRootRl().getContext());
                    if (smsHost != null && smsHost.getWindow() != null) {
                        int bgColor = isDarkMode(smsHost, current) ? 0xFF111214 : 0xFFFFFFFF;
                        smsHost.getWindow().setBackgroundDrawable(new ColorDrawable(bgColor));
                    }
                    main.post(() -> handoffSms(current, view));
                    return;
                }
                main.post(() -> {
                    if (session != current)
                        return;
                    if (view.getTitleContentTV() != null) {
                        view.getTitleContentTV().setText(current.appName + " · 手机号认证");
                    }
                    AlicomFusionInputView input = view.getInputView();
                    if (!autoInput && input != null && input.getInputNumberET() != null
                            && !current.phoneNumber.isEmpty()
                            && TextUtils.isEmpty(input.getInputNumberET().getText())) {
                        // The default login strategy disables SDK auto-fill;
                        // populate the editable field without replacing user input.
                        input.getInputNumberET().setText(current.phoneNumber);
                        input.getInputNumberET().setSelection(current.phoneNumber.length());
                    }
                    if (input != null && input.getAgreePrivacy() != null) {
                        input.getAgreePrivacy().setChecked(false);
                    }
                    if (input != null && input.getPrivacyTV() != null) {
                        configurePrivacy(input.getPrivacyTV(), current);
                    }
                });
            }

            @Override
            public void onSMSSendVerifyUICustomView(String templateId, String nodeId,
                    AlicomFusionUpSMSView view, String receivePhoneNumber, String verifyCode) {
                main.post(() -> {
                    if (session == current && view.getTitleContentTV() != null) {
                        view.getTitleContentTV().setText(current.appName + " · 手机号认证");
                    }
                });
            }
        };
    }

    private StateListDrawable loginButtonBackground() {
        float radius =
                14 * (context == null ? 1f : context.getResources().getDisplayMetrics().density);
        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(0xFF007CE0);
        pressed.setCornerRadius(radius);
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0xFF0092FF);
        normal.setCornerRadius(radius);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed}, pressed);
        states.addState(new int[0], normal);
        return states;
    }

    // Vertical rhythm of the content block, in dp relative to the top of the
    // masked number. The SDK only accepts fixed offsets, so the block's screen
    // position is computed from the screen height before the page is created
    // (see numberPageLayout); the overlay then follows the vendor views'
    // measured bounds (see alignOverlay).
    private static final int BLOCK_TOP_ABOVE_NUMBER_DP = 136;
    private static final int LOGIN_BELOW_NUMBER_DP = 58;
    private static final int LOGIN_HEIGHT_DP = 52;
    private static final int OTHER_BELOW_LOGIN_DP = 14;
    private static final int PRIVACY_BELOW_NUMBER_DP = 196;
    // Block top to the bottom of a two-line agreement.
    private static final int BLOCK_HEIGHT_DP = BLOCK_TOP_ABOVE_NUMBER_DP + 244;
    // Block centre as a fraction of the screen height; slightly above the
    // middle reads as centred and leaves room for the keyboard-free bottom.
    private static final float BLOCK_CENTER_RATIO = 0.46f;
    private static final int CLOSE_ROW_DP = 56;
    private static final int BOTTOM_RESERVE_DP = 56;
    // The SDK body starts below the status bar plus a reserved title area,
    // even with the nav bar hidden (about 100dp in total on a measured
    // device). An error here shifts the vendor views uniformly; the overlay
    // still follows them because it reads their real bounds.
    private static final int RESERVED_TITLE_DP = 56;

    /** Tracks last aligned geometry/theme so OnGlobalLayoutListener never thrashes. */
    private static final class PageAlignState {
        boolean vendorViewsHidden;
        boolean countryCodeHidden;
        Boolean appliedDark;
        int lastNumberTop = Integer.MIN_VALUE;
        int lastLoginBottom = Integer.MIN_VALUE;
        int lastStatusInset = Integer.MIN_VALUE;
        int lastHeaderHeight = Integer.MIN_VALUE;
        int lastPillNumberTop = Integer.MIN_VALUE;
        int lastPillNumberHeight = Integer.MIN_VALUE;
        int lastPillRootWidth = Integer.MIN_VALUE;
        int lastPillWidth = Integer.MIN_VALUE;
    }

    /** SDK offsets for one page, computed before the vendor page is created. */
    private static final class NumberPageLayout {
        final int bodyTopDp;
        final int numberOffsetDp;
        final int loginOffsetDp;
        final int privacyOffsetDp;

        NumberPageLayout(int bodyTopDp, int numberOffsetDp) {
            this.bodyTopDp = bodyTopDp;
            this.numberOffsetDp = numberOffsetDp;
            this.loginOffsetDp = numberOffsetDp + LOGIN_BELOW_NUMBER_DP;
            this.privacyOffsetDp = numberOffsetDp + PRIVACY_BELOW_NUMBER_DP;
        }
    }

    private static NumberPageLayout numberPageLayout(Context context) {
        android.util.DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        float density = metrics.density;
        int screenDp = Math.round(metrics.heightPixels / density);
        int statusDp = 24;
        int statusId =
                context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (statusId != 0)
            statusDp = Math.round(context.getResources().getDimensionPixelSize(statusId) / density);
        int bodyTopDp = statusDp + RESERVED_TITLE_DP;
        // Number top on screen that puts the block centre at the target ratio,
        // kept below the close button row and above the bottom reserve.
        int numberTop = Math.round(
                screenDp * BLOCK_CENTER_RATIO - BLOCK_HEIGHT_DP / 2f + BLOCK_TOP_ABOVE_NUMBER_DP);
        int minNumberTop = statusDp + CLOSE_ROW_DP + BLOCK_TOP_ABOVE_NUMBER_DP;
        int maxNumberTop =
                screenDp - BOTTOM_RESERVE_DP - BLOCK_HEIGHT_DP + BLOCK_TOP_ABOVE_NUMBER_DP;
        numberTop = Math.max(minNumberTop, Math.min(numberTop, maxNumberTop));
        return new NumberPageLayout(bodyTopDp, Math.max(0, numberTop - bodyTopDp));
    }

    /**
     * The SDK must keep drawing the masked number, login button and carrier
     * agreement. Everything else is hidden and replaced by an app-owned XML
     * overlay registered through the vendor's public addAuthRegisterXmlConfig.
     */
    private void configureNumberPage(FusionNumberAuthModel model, Session current) {
        Context viewContext = activity != null ? activity : context;
        NumberPageLayout layout = numberPageLayout(viewContext);
        boolean isDark = isDarkMode(viewContext, current);
        int backgroundColor = isDark ? 0xFF111214 : 0xFFFFFFFF;
        int surfaceColor = isDark ? 0xFF1C1E22 : 0xFFFFFFFF;
        int numberColor = isDark ? 0xFFF5F5F7 : 0xFF17191D;
        int privacyTextColor = isDark ? 0xFFB6BBC4 : 0xFF626872;
        int primaryColor = 0xFF0092FF;

        android.util.DisplayMetrics metrics = viewContext.getResources().getDisplayMetrics();
        int screenWidthDp = Math.round(metrics.widthPixels / metrics.density);
        int alertWidthDp = Math.min(420, Math.max(280, screenWidthDp - 24));
        android.graphics.drawable.Drawable alertCloseDrawable =
                AppCompatResources.getDrawable(viewContext, R.drawable.aliyun_fusion_auth_close);
        if (alertCloseDrawable != null) {
            alertCloseDrawable = alertCloseDrawable.mutate();
            alertCloseDrawable.setTint(privacyTextColor);
        }

        boolean isLoginScene = "100001".equals(current.sceneId);
        model.setExpandAuthPageCheckedScope(true);
        model.getBuilder()
                .setNavHidden(true)
                .setAuthPageActIn("aliyun_fusion_auth_fade_in", "aliyun_fusion_auth_fade_out")
                .setAuthPageActOut("aliyun_fusion_auth_fade_in", "aliyun_fusion_auth_fade_out")
                .setHiddenLoading(current.retainNumberPage)
                .setStatusBarColor(backgroundColor)
                // Light status-bar icons are requested when the background is dark;
                // setLightColor(true) turns on dark icons for light backgrounds.
                .setLightColor(!isDark)
                .setBottomNavColor(backgroundColor)
                .setLogoHidden(true)
                .setSloganHidden(true)
                .hiddenLoginText(true)
                .hiddenSwtichLogin(true)
                .setSwitchAccHidden(true)
                .hiddenNumberCountry(false)
                .setNumberLayoutGravity(Gravity.CENTER_HORIZONTAL)
                .setNumberFieldOffsetX(0)
                .setNumFieldOffsetY(layout.numberOffsetDp)
                .setNumberSizeDp(26)
                .setNumberTypeface(Typeface.DEFAULT_BOLD)
                .setNumberColor(numberColor)
                .setLogBtnText(isLoginScene ? "本机号码一键登录" : "本机号码一键认证")
                .setLogBtnTextSizeDp(16)
                .setLogBtnTypeface(Typeface.DEFAULT_BOLD)
                .setLogBtnTextColor(0xFFFFFFFF)
                .setLogBtnBgStateListDrawable(loginButtonBackground())
                .setLogBtnHeight(LOGIN_HEIGHT_DP)
                .setLogBtnMarginLeftAndRight(30)
                .setLogBtnLayoutGravity(Gravity.CENTER_HORIZONTAL)
                .setLogBtnOffsetY(layout.loginOffsetDp)
                // One-tap consent modal when user taps login before checking the box:
                // confirming immediately accepts and continues one-click login.
                .setLogBtnToastHidden(true)
                .setPrivacyAlertIsNeedShow(true)
                .setPrivacyAlertIsNeedAutoLogin(true)
                .setTapPrivacyAlertMaskCloseAlert(true)
                .setPrivacyAlertMaskIsNeedShow(true)
                .setPrivacyAlertMaskAlpha(0.45f)
                .setPrivacyAlertAlignment(Gravity.BOTTOM)
                .setPrivacyAlertWidth(alertWidthDp)
                .setPrivacyAlertOffsetY(16)
                .setPrivacyAlertCornerRadiusArray(new int[] {24, 24, 24, 24})
                .setPrivacyAlertBackgroundColor(surfaceColor)
                .setPrivacyAlertTitleBackgroundColor(surfaceColor)
                .setPrivacyAlertContentBackgroundColor(surfaceColor)
                .setPrivacyAlertTitleContent("服务协议与隐私保护")
                .setPrivacyAlertTitleColor(numberColor)
                .setPrivacyAlertTitleTextSize(18)
                .setPrivacyAlertTitleAlignment(Gravity.CENTER)
                .setPrivacyAlertTitleTypeface(Typeface.DEFAULT_BOLD)
                .setPrivacyAlertBefore("为了保障你的账号安全与合法权益，请先阅读并同意")
                .setPrivacyAlertEnd("。")
                .setPrivacyAlertContentBaseColor(privacyTextColor)
                .setPrivacyAlertContentColor(primaryColor)
                .setPrivacyAlertOneColor(primaryColor)
                .setPrivacyAlertTwoColor(primaryColor)
                .setPrivacyAlertOperatorColor(primaryColor)
                .setPrivacyAlertContentAlignment(Gravity.CENTER)
                .setPrivacyAlertContentHorizontalMargin(22)
                .setPrivacyAlertContentVerticalMargin(12)
                .setPrivacyAlertContentTextSize(14)
                .setPrivacyAlertBtnContent(isLoginScene ? "同意并登录" : "同意并认证")
                .setPrivacyAlertBtnTextColor(0xFFFFFFFF)
                .setPrivacyAlertBtnTextSize(16)
                .setPrivacyAlertBtnHeigth(50)
                .setPrivacyAlertBtnHorizontalMargin(22)
                .setPrivacyAlertBtnVerticalMargin(16)
                .setPrivacyAlertBtnTypeface(Typeface.DEFAULT_BOLD)
                .setPrivacyAlertBtnBgStateListDrawable(loginButtonBackground())
                .setPrivacyAlertCloseBtnShow(true)
                .setPrivacyAlertCloseImagDrawable(alertCloseDrawable)
                .setPrivacyAlertCloseImgWidth(18)
                .setPrivacyAlertCloseImgHeight(18)
                .setAppPrivacyOne(protocolTitle(current.termsTitle), current.termsUrl)
                .setAppPrivacyTwo(protocolTitle(current.privacyTitle), current.privacyUrl)
                .setVendorPrivacyPrefix("《")
                .setVendorPrivacySuffix("》")
                .setAppPrivacyColor(privacyTextColor, primaryColor)
                .setPrivacyOneColor(primaryColor)
                .setPrivacyTwoColor(primaryColor)
                .setPrivacyOperatorColor(primaryColor)
                .setPrivacyTextSizeDp(13)
                .setPrivacyBefore("我已阅读并同意")
                .setPrivacyState(false)
                .setCheckboxHidden(false)
                .setCheckBoxWidth(18)
                .setCheckBoxHeight(18)
                .setCheckedImgDrawable(AppCompatResources.getDrawable(
                        viewContext, R.drawable.aliyun_fusion_auth_checkbox_checked))
                .setUncheckedImgDrawable(AppCompatResources.getDrawable(
                        viewContext, R.drawable.aliyun_fusion_auth_checkbox_unchecked))
                .setProtocolLayoutGravity(Gravity.CENTER_HORIZONTAL)
                .setPrivacyMargin(30)
                .setPrivacyOffsetY(layout.privacyOffsetDp)
                .setProtocolAction("com.fusion.auth")
                .setPackageName(context.getPackageName());

        model.addAuthRegisterXmlConfig(new AuthRegisterXmlConfig.Builder()
                        .setLayout(R.layout.aliyun_fusion_auth_number_page,
                                new AbstractPnsViewDelegate() {
                                    @Override
                                    public void onViewCreated(View view) {
                                        bindNumberPage(view, model, current, layout);
                                    }
                                })
                        .build());

        model.setUiClickListener(new AuthUIControlClickListener() {
            @Override
            public void onClick(String code, Context ctx, String jsonStr) {
                if ("700002".equals(code) && !model.isPrivacyAlertIsNeedShow()) {
                    Toast.makeText(ctx, "请先阅读并勾选协议", Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    private void bindNumberPage(
            View root, FusionNumberAuthModel model, Session current, NumberPageLayout layout) {
        final PageAlignState alignState = new PageAlignState();
        applyOverlayTheme(root, isDarkMode(root.getContext(), current));

        TextView greetingView = root.findViewById(R.id.aliyun_fusion_auth_greeting);
        if (greetingView != null) {
            if (!current.greeting.isEmpty()) {
                greetingView.setText(current.greeting);
                greetingView.setVisibility(View.VISIBLE);
            } else {
                greetingView.setVisibility(View.GONE);
            }
        }
        TextView subtitleView = root.findViewById(R.id.aliyun_fusion_auth_subtitle);
        if (subtitleView != null) {
            subtitleView.setText("100001".equals(current.sceneId)
                            ? "本机号码一键认证 · 未注册将自动创建账号"
                            : "本机号码安全认证");
        }

        // Dynamic secondary login entries: only render entries explicitly allowed by config.
        TextView phoneInputBtn = root.findViewById(R.id.aliyun_fusion_auth_phone_input);
        TextView alternateBtn = root.findViewById(R.id.aliyun_fusion_auth_alternate_login);
        TextView emailBtn = root.findViewById(R.id.aliyun_fusion_auth_email_login);
        View divider1 = root.findViewById(R.id.aliyun_fusion_auth_divider_1);
        View secondaryRow = root.findViewById(R.id.aliyun_fusion_auth_secondary_entries);

        boolean showPhoneInput = current.allowSmsFallback && !current.phoneInputLabel.isEmpty();
        boolean showAlternate = !current.alternateLoginLabel.isEmpty();
        boolean showEmail = !current.emailLoginLabel.isEmpty();

        if (phoneInputBtn != null) {
            if (showPhoneInput) {
                phoneInputBtn.setText(current.phoneInputLabel);
                phoneInputBtn.setVisibility(View.VISIBLE);
                phoneInputBtn.setOnClickListener(ignored -> {
                    if (session != current)
                        return;
                    current.switchingNumber = true;
                    model.otherPhoneLogin();
                });
            } else {
                phoneInputBtn.setVisibility(View.GONE);
            }
        }
        if (alternateBtn != null) {
            if (showAlternate) {
                alternateBtn.setText(current.alternateLoginLabel);
                alternateBtn.setVisibility(View.VISIBLE);
                alternateBtn.setOnClickListener(ignored -> {
                    if (session != current)
                        return;
                    fail(current, "alternative_login", "已选择其他登录方式", null);
                });
            } else {
                alternateBtn.setVisibility(View.GONE);
            }
        }
        if (emailBtn != null) {
            if (showEmail) {
                emailBtn.setText(current.emailLoginLabel);
                emailBtn.setVisibility(View.VISIBLE);
                emailBtn.setOnClickListener(ignored -> {
                    if (session != current)
                        return;
                    fail(current, "email_login", "已选择邮箱登录", null);
                });
            } else {
                emailBtn.setVisibility(View.GONE);
            }
        }
        if (divider1 != null) {
            divider1.setVisibility(showAlternate && showEmail ? View.VISIBLE : View.GONE);
        }
        if (secondaryRow != null) {
            secondaryRow.setVisibility(showAlternate || showEmail ? View.VISIBLE : View.GONE);
        }

        ViewTreeObserver.OnGlobalLayoutListener layoutListener = () -> {
            if (session != current)
                return;
            alignOverlay(root, current, layout, alignState);
        };
        root.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                ViewTreeObserver observer = v.getViewTreeObserver();
                if (observer.isAlive()) {
                    observer.removeOnGlobalLayoutListener(layoutListener);
                }
                v.removeOnAttachStateChangeListener(this);
            }
        });

        current.loadingShield = root.findViewById(R.id.aliyun_fusion_auth_loading_shield);
        current.loadingButton = root.findViewById(R.id.aliyun_fusion_auth_loading_button);
        if (current.loadingButton != null) {
            current.loadingButton.setBackground(loginButtonBackground());
        }

        View closeButton = root.findViewById(R.id.aliyun_fusion_auth_close);
        if (closeButton != null) {
            closeButton.setOnClickListener(ignored -> {
                if (session == current && !current.numberPageRetained) {
                    fail(current, "cancelled", "已取消手机号认证", null);
                }
            });
        }
    }

    private void setNumberPageAuthorizing(Session current, boolean authorizing) {
        if (current.loadingShield == null)
            return;
        float density = current.loadingShield.getResources().getDisplayMetrics().density;
        current.loadingShield.setElevation(authorizing ? 24f * density : 0f);
        current.loadingShield.setVisibility(authorizing ? View.VISIBLE : View.GONE);
        if (current.vendorLoginButton != null) {
            current.vendorLoginButton.setVisibility(authorizing ? View.INVISIBLE : View.VISIBLE);
        }
        if (authorizing) {
            current.loadingShield.bringToFront();
        }
    }

    private static void applyOverlayTheme(View root, boolean isDark) {
        float density = root.getResources().getDisplayMetrics().density;
        int backgroundColor = isDark ? 0xFF111214 : 0xFFFFFFFF;
        int textPrimary = isDark ? 0xFFF5F5F7 : 0xFF17191D;
        int textSecondary = isDark ? 0xFFB6BBC4 : 0xFF626872;
        int dividerColor = isDark ? 0x33FFFFFF : 0x2617191D;

        root.setBackgroundColor(backgroundColor);
        View phoneBadge = root.findViewById(R.id.aliyun_fusion_auth_phone_badge);
        if (phoneBadge != null) {
            GradientDrawable badgeBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {
                            isDark ? 0x3D0092FF : 0x260092FF,
                            isDark ? 0x1A0092FF : 0x0F0092FF,
                    });
            badgeBg.setCornerRadius(20f * density);
            badgeBg.setStroke(Math.max(1, Math.round(density)), isDark ? 0x3D0092FF : 0x240092FF);
            phoneBadge.setBackground(badgeBg);
        }
        ImageView closeButton = root.findViewById(R.id.aliyun_fusion_auth_close);
        if (closeButton != null) {
            closeButton.setColorFilter(textPrimary);
        }
        TextView greetingView = root.findViewById(R.id.aliyun_fusion_auth_greeting);
        if (greetingView != null) {
            greetingView.setTextColor(textPrimary);
        }
        TextView subtitleView = root.findViewById(R.id.aliyun_fusion_auth_subtitle);
        if (subtitleView != null) {
            subtitleView.setTextColor(textSecondary);
        }
        View divider1 = root.findViewById(R.id.aliyun_fusion_auth_divider_1);
        if (divider1 != null) {
            divider1.setBackgroundColor(dividerColor);
        }
        View switchPill = root.findViewById(R.id.aliyun_fusion_auth_phone_input);
        if (switchPill != null) {
            GradientDrawable pillNormal = new GradientDrawable();
            pillNormal.setColor(isDark ? 0x2E0092FF : 0x1A0092FF);
            pillNormal.setCornerRadius(14f * density);
            pillNormal.setStroke(
                    Math.max(1, Math.round(density)), isDark ? 0x4D0092FF : 0x330092FF);
            GradientDrawable pillPressed = new GradientDrawable();
            pillPressed.setColor(isDark ? 0x470092FF : 0x2E0092FF);
            pillPressed.setCornerRadius(14f * density);
            pillPressed.setStroke(
                    Math.max(1, Math.round(density)), isDark ? 0x660092FF : 0x470092FF);
            StateListDrawable pillStates = new StateListDrawable();
            pillStates.addState(new int[] {android.R.attr.state_pressed}, pillPressed);
            pillStates.addState(new int[0], pillNormal);
            switchPill.setBackground(pillStates);
            switchPill.setElevation(12f * density);
        }
    }

    /**
     * Places the overlay from the vendor views' real bounds, because the SDK
     * body starts below a reserved title area whose height depends on the
     * device. Uses PageAlignState so unchanged layout passes are no-ops.
     */
    private static void alignOverlay(
            View root, Session current, NumberPageLayout layout, PageAlignState state) {
        View page = root.getRootView();
        float density = root.getResources().getDisplayMetrics().density;
        if (!state.vendorViewsHidden) {
            hideVendorView(page, com.alicom.fusion.auth.R.id.tv_otherNumber);
            hideVendorView(page, com.alicom.fusion.auth.R.id.tv_logintext);
            state.vendorViewsHidden = true;
        }

        if (!state.countryCodeHidden) {
            state.countryCodeHidden = hideCountryCode(page);
        }

        boolean isDark = isDarkMode(page.getContext(), current);
        if (state.appliedDark == null || state.appliedDark != isDark) {
            state.appliedDark = isDark;
            applyOverlayTheme(root, isDark);
            View numberContainer =
                    page.findViewById(com.alicom.fusion.auth.R.id.authsdk_number_view);
            if (numberContainer instanceof ViewGroup) {
                int numberColor = isDark ? 0xFFF6F6F6 : 0xFF17191D;
                ViewGroup group = (ViewGroup) numberContainer;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child instanceof TextView) {
                        ((TextView) child).setTextColor(numberColor);
                    }
                }
            }
        }

        int[] rootLocation = new int[2];
        root.getLocationOnScreen(rootLocation);
        Rect visible = new Rect();
        root.getWindowVisibleDisplayFrame(visible);
        int statusInset = Math.max(0, visible.top - rootLocation[1]);
        if (statusInset != state.lastStatusInset) {
            state.lastStatusInset = statusInset;
            View closeButton = root.findViewById(R.id.aliyun_fusion_auth_close);
            if (closeButton != null) {
                closeButton.setTranslationY(statusInset);
            }
        }

        int bodyTop = Math.round(layout.bodyTopDp * density);
        View numberView = page.findViewById(com.alicom.fusion.auth.R.id.authsdk_number_view);
        int numberTop = vendorTop(page, com.alicom.fusion.auth.R.id.authsdk_number_view,
                rootLocation[1], bodyTop + Math.round(layout.numberOffsetDp * density));
        int numberHeight = numberView != null && numberView.getHeight() > 0
                ? numberView.getHeight()
                : Math.round(36 * density);
        View header = root.findViewById(R.id.aliyun_fusion_auth_header);
        int headerHeight = header != null ? header.getHeight() : 0;
        if (header != null && headerHeight > 0
                && (numberTop != state.lastNumberTop || headerHeight != state.lastHeaderHeight)) {
            state.lastNumberTop = numberTop;
            state.lastHeaderHeight = headerHeight;
            int headerTop = Math.max(statusInset + Math.round(CLOSE_ROW_DP * density),
                    numberTop - headerHeight - Math.round(20 * density));
            placeOverlayView(header, headerTop);
        }

        // Position the sleek "换号" pill immediately to the right of the centered masked number.
        View switchPill = root.findViewById(R.id.aliyun_fusion_auth_phone_input);
        if (switchPill != null && switchPill.getVisibility() == View.VISIBLE
                && switchPill.getWidth() > 0 && root.getWidth() > 0
                && (numberTop != state.lastPillNumberTop
                        || numberHeight != state.lastPillNumberHeight
                        || root.getWidth() != state.lastPillRootWidth
                        || switchPill.getWidth() != state.lastPillWidth)) {
            state.lastPillNumberTop = numberTop;
            state.lastPillNumberHeight = numberHeight;
            state.lastPillRootWidth = root.getWidth();
            state.lastPillWidth = switchPill.getWidth();
            int centerX = root.getWidth() / 2;
            float measuredNumberWidth = 178f * density;
            if (numberView instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) numberView;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View child = group.getChildAt(i);
                    if (child instanceof TextView && child.getVisibility() == View.VISIBLE) {
                        CharSequence text = ((TextView) child).getText();
                        String str = text != null ? text.toString().trim() : "";
                        if (!str.isEmpty() && !"+86".equals(str)) {
                            float measured = ((TextView) child).getPaint().measureText(str);
                            if (measured > 0f) {
                                measuredNumberWidth = measured;
                            }
                            int[] numLoc = new int[2];
                            child.getLocationOnScreen(numLoc);
                            if (child.getWidth() > 0) {
                                centerX = numLoc[0] - rootLocation[0] + child.getWidth() / 2;
                            }
                            break;
                        }
                    }
                }
            }
            int pillWidth = switchPill.getWidth();
            int pillHeight = switchPill.getHeight();
            int maxX = Math.max(0, root.getWidth() - Math.round(20 * density) - pillWidth);
            int targetX = Math.min(
                    centerX + Math.round(measuredNumberWidth / 2f) + Math.round(10 * density),
                    maxX);
            int targetY = numberTop + (numberHeight - pillHeight) / 2;
            switchPill.setTranslationX(targetX - switchPill.getLeft());
            switchPill.setTranslationY(targetY - switchPill.getTop());
            switchPill.setAlpha(1f);
        }

        View login = page.findViewById(com.alicom.fusion.auth.R.id.authsdk_login_view);
        if (login != null) {
            current.vendorLoginButton = login;
        }
        int loginTop = login != null && login.getHeight() > 0
                ? vendorTop(
                          page, com.alicom.fusion.auth.R.id.authsdk_login_view, rootLocation[1], 0)
                : bodyTop + Math.round(layout.loginOffsetDp * density);
        int loginHeight = login != null && login.getHeight() > 0
                ? login.getHeight()
                : Math.round(LOGIN_HEIGHT_DP * density);
        int loginBottom = loginTop + loginHeight;

        if (loginBottom != state.lastLoginBottom) {
            state.lastLoginBottom = loginBottom;
            View secondaryRow = root.findViewById(R.id.aliyun_fusion_auth_secondary_entries);
            if (secondaryRow != null && secondaryRow.getVisibility() == View.VISIBLE) {
                placeOverlayView(
                        secondaryRow, loginBottom + Math.round(OTHER_BELOW_LOGIN_DP * density));
            }
            if (current.loadingButton != null) {
                ViewGroup.LayoutParams lp = current.loadingButton.getLayoutParams();
                if (lp != null && lp.height != loginHeight) {
                    lp.height = loginHeight;
                    current.loadingButton.setLayoutParams(lp);
                }
                current.loadingButton.setTranslationY(loginTop - current.loadingButton.getTop());
            }
        }
    }

    /** Hides the +86 country code prefix once, leaving only the masked phone number. */
    private static boolean hideCountryCode(View page) {
        TextView country = findCountryCode(page);
        if (country != null) {
            if (country.getVisibility() != View.GONE) {
                country.setVisibility(View.GONE);
            }
            return true;
        }
        return false;
    }

    private static TextView findCountryCode(View view) {
        if (view instanceof TextView
                && "+86".equals(((TextView) view).getText().toString().trim())) {
            return (TextView) view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findCountryCode(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void hideVendorView(View page, int id) {
        View view = page.findViewById(id);
        if (view != null && view.getVisibility() != View.GONE)
            view.setVisibility(View.GONE);
    }

    /** Top of a vendor view relative to the overlay root, or the fallback. */
    private static int vendorTop(View page, int id, int rootScreenTop, int fallback) {
        View view = page.findViewById(id);
        if (view == null || view.getHeight() == 0)
            return fallback;
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[1] - rootScreenTop;
    }

    private static void placeOverlayView(View view, int top) {
        view.setTranslationY(top - view.getTop());
        view.setAlpha(1f);
    }

    private void handoffSms(Session current, AlicomFusionVerifyCodeView view) {
        if (session != current || current.smsReady || current.smsHandoffScheduled)
            return;
        current.smsHandoffScheduled = true;
        notifyStage(current, "smsSwitching", () -> completeSmsHandoff(current, view));
    }

    private void notifyStage(Session current, String stage, Runnable completion) {
        if (session != current)
            return;
        if (channel == null || TextUtils.isEmpty(current.stageRequestId)) {
            if (completion != null)
                completion.run();
            return;
        }
        Map<String, Object> args = new HashMap<>();
        args.put("requestId", current.stageRequestId);
        args.put("stage", stage);
        channel.invokeMethod("authStageChanged", args, new MethodChannel.Result() {
            private void done() {
                if (completion != null)
                    main.post(() -> {
                        if (session == current)
                            completion.run();
                    });
            }
            @Override
            public void success(Object value) {
                done();
            }
            @Override
            public void error(String code, String message, Object details) {
                done();
            }
            @Override
            public void notImplemented() {
                done();
            }
        });
    }

    private static Activity unwrapActivity(Context viewContext) {
        while (viewContext instanceof ContextWrapper && !(viewContext instanceof Activity)) {
            Context base = ((ContextWrapper) viewContext).getBaseContext();
            if (base == viewContext)
                break;
            viewContext = base;
        }
        return viewContext instanceof Activity ? (Activity) viewContext : null;
    }

    private void registerSmsLifecycleCallbacks(Session current) {
        if (current.smsLifecycleCallbacks != null || context == null)
            return;
        Context appContext = context.getApplicationContext();
        if (!(appContext instanceof Application))
            return;
        Application.ActivityLifecycleCallbacks callbacks =
                new Application.ActivityLifecycleCallbacks() {
                    @Override
                    public void onActivityCreated(Activity a, Bundle savedInstanceState) {}

                    @Override
                    public void onActivityStarted(Activity a) {}

                    @Override
                    public void onActivityResumed(Activity a) {
                        if (session == current && a == current.smsActivity
                                && current.smsBackgrounded) {
                            // The hidden SMS Activity surfaced unexpectedly (e.g., MainActivity
                            // closed via Back). Finish it synchronously before returning so it
                            // never flashes a blank screen or lingers in the task stack.
                            if (!a.isFinishing()) {
                                a.finish();
                                a.overridePendingTransition(0, 0);
                            }
                            main.post(() -> fail(current, "cancelled", "已取消手机号认证", null));
                        }
                    }

                    @Override
                    public void onActivityPaused(Activity a) {
                        if (session == current && a == current.smsActivity && current.smsReady) {
                            current.smsBackgrounded = true;
                        }
                    }

                    @Override
                    public void onActivityStopped(Activity a) {}

                    @Override
                    public void onActivitySaveInstanceState(Activity a, Bundle outState) {}

                    @Override
                    public void onActivityDestroyed(Activity a) {
                        if (session == current && a == current.smsActivity) {
                            current.smsActivity = null;
                            current.smsView = null;
                            main.post(()
                                              -> fail(current, "sms_session_expired",
                                                      "短信认证已过期，请重新获取验证码", null));
                        }
                    }
                };
        current.smsLifecycleCallbacks = callbacks;
        ((Application) appContext).registerActivityLifecycleCallbacks(callbacks);
    }

    private void unregisterSmsLifecycleCallbacks(Session current) {
        if (current.smsLifecycleCallbacks == null)
            return;
        Application.ActivityLifecycleCallbacks callbacks = current.smsLifecycleCallbacks;
        current.smsLifecycleCallbacks = null;
        if (context != null && context.getApplicationContext() instanceof Application) {
            ((Application) context.getApplicationContext())
                    .unregisterActivityLifecycleCallbacks(callbacks);
        }
    }

    private void completeSmsHandoff(Session current, AlicomFusionVerifyCodeView view) {
        if (session != current || current.smsReady)
            return;
        Activity smsHost = unwrapActivity(view.getRootRl().getContext());
        if (smsHost == null || activity == null || activity.isFinishing()) {
            fail(current, "sms_ui_unavailable", "无法返回短信输入页面，请重试", null);
            return;
        }
        current.smsView = view;
        current.smsActivity = smsHost;
        current.smsReady = true;
        current.smsSessionId = UUID.randomUUID().toString();
        // Keep the SDK Activity alive behind the existing Flutter Activity: its
        // onDestroy releases the SMS manager needed by the public custom UI APIs.
        // Never call setVisible(false) on smsActivity: Android 6+ throws
        // IllegalStateException ("did not call finish() prior to onResume() completing")
        // whenever a client-invisible Activity resumes without finishing.
        if (current.smsActivity != activity) {
            registerSmsLifecycleCallbacks(current);
            Intent intent = new Intent(current.smsActivity, activity.getClass());
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            current.smsActivity.startActivity(intent);
            current.smsActivity.overridePendingTransition(0, 0);
        }
        current.originalReplied = true;
        current.result.error("app_sms_ready", "请输入手机号",
                Collections.singletonMap("sessionId", current.smsSessionId));
    }

    private void handleSmsCommand(MethodCall call, MethodChannel.Result result) {
        Session current = session;
        if (current == null || !current.smsReady || current.smsView == null
                || !current.smsSessionId.equals(argument(call, "sessionId"))) {
            result.error("sms_session_expired", "短信认证已过期，请重新获取验证码", null);
            return;
        }
        if (!Boolean.TRUE.equals(call.argument("privacyAccepted"))) {
            result.error("privacy_not_accepted", "请先阅读并勾选同意下方协议", null);
            return;
        }
        boolean sending = "sendSmsCode".equals(call.method);
        String phone = argument(call, "phone");
        String code = argument(call, "code");
        if (!phone.matches("1[3-9][0-9]{9}")
                || (!sending
                        && (!code.matches("[0-9]{4,8}") || !phone.equals(current.smsSentPhone)))) {
            result.error("invalid_arguments", "请为当前手机号获取验证码后再提交", null);
            return;
        }
        if (current.smsReply != null) {
            result.error("busy", "短信认证正在进行，请稍候", null);
            return;
        }
        current.smsReply = result;
        current.smsOperation = sending ? "send" : "verify";
        if (sending)
            current.smsSentPhone = null;
        current.smsRequestedPhone = phone;
        current.phoneNumber = phone;
        current.smsTimeout = () -> fail(current, "timeout", "短信认证超时，请重新获取验证码", null);
        main.postDelayed(current.smsTimeout, 30_000);
        try {
            AlicomFusionInputView input = current.smsView.getInputView();
            if (input != null) {
                if (input.getAgreePrivacy() != null)
                    input.getAgreePrivacy().setChecked(true);
                if (input.getInputNumberET() != null)
                    input.getInputNumberET().setText(phone);
            }
            if (sending)
                current.smsView.verifyCodeBtnClick(phone);
            else
                current.smsView.submitVerifyCodeBtnClick(phone, code);
        } catch (RuntimeException | LinkageError error) {
            fail(current, "sms_failed", "短信认证失败，请重新获取验证码", null);
        }
    }

    private MethodChannel.Result takeSmsReply(Session current) {
        MethodChannel.Result reply = current.smsReply;
        current.smsReply = null;
        current.smsOperation = null;
        current.smsRequestedPhone = null;
        if (current.smsTimeout != null)
            main.removeCallbacks(current.smsTimeout);
        current.smsTimeout = null;
        return reply;
    }

    private void resolveSms(Session current, Object value) {
        MethodChannel.Result reply = takeSmsReply(current);
        if (reply != null)
            reply.success(value);
    }

    private void smsError(Session current, String code, String message) {
        MethodChannel.Result reply = takeSmsReply(current);
        if (reply != null)
            reply.error(code, message, null);
    }

    private static boolean isDarkMode(Context context, Session current) {
        if (current != null && current.darkMode != null) {
            return current.darkMode;
        }
        int uiMode = context.getResources().getConfiguration().uiMode;
        return (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void configurePrivacy(TextView view, Session current) {
        String prefix = "我已阅读并同意";
        String text = prefix + current.termsTitle + "和" + current.privacyTitle;
        SpannableString agreement = new SpannableString(text);
        addProtocolLink(agreement, prefix.length(), current.termsTitle, current.termsUrl);
        addProtocolLink(agreement, prefix.length() + current.termsTitle.length() + 1,
                current.privacyTitle, current.privacyUrl);
        view.setText(agreement);
        view.setMovementMethod(LinkMovementMethod.getInstance());
    }

    private void addProtocolLink(Spannable text, int start, String name, String url) {
        text.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                Intent intent = new Intent(widget.getContext(), FusionAuthProtocolActivity.class);
                intent.putExtra(Constant.PROTOCOL_WEB_VIEW_URL, url);
                intent.putExtra(Constant.PROTOCOL_WEB_VIEW_NAME, name);
                widget.getContext().startActivity(intent);
            }
        }, start, start + name.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static String protocolTitle(String title) {
        return title.startsWith("《") && title.endsWith("》") ? title : "《" + title + "》";
    }

    private static String argument(MethodCall call, String name) {
        Object value = call.argument(name);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static long number(Object value, long fallback) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong(((String) value).trim());
            } catch (NumberFormatException ignored) {
                // Use the bounded default below.
            }
        }
        return fallback;
    }

    private static boolean isHttpsUrl(String value) {
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && !TextUtils.isEmpty(uri.getHost())
                    && uri.getUserInfo() == null;
        } catch (URISyntaxException error) {
            return false;
        }
    }

    private static boolean isCancellation(Session current, AlicomFusionEvent event) {
        return event != null
                && FusionAuthEventPolicy.isCancellation(
                        event.getErrorCode(), event.getInnerCode(), current.switchingNumber);
    }

    private void fail(Session current, String code, String message, AlicomFusionEvent event) {
        if (current == null || session != current)
            return;
        Map<String, String> details = new HashMap<>();
        if (event != null) {
            // Do not expose vendor messages, carrier payloads, tokens or phone numbers.
            details.put("sdkCode", event.getErrorCode());
            details.put("requestId", event.getRequestId());
        }
        smsError(current, code, message);
        release(current);
        if (!current.originalReplied) {
            current.originalReplied = true;
            current.result.error(code, message, details);
        }
    }

    private void release(Session current) {
        session = null; // Ignore callbacks emitted while the SDK closes its activities.
        unregisterSmsLifecycleCallbacks(current);
        current.smsBackgrounded = false;
        main.removeCallbacks(current.authTimeout);
        main.removeCallbacks(current.sessionTimeout);
        if (current.sdkReadyCheck != null) {
            main.removeCallbacks(current.sdkReadyCheck);
            current.sdkReadyCheck = null;
        }
        if (current.smsTimeout != null)
            main.removeCallbacks(current.smsTimeout);
        FusionAuthProtocolActivity.closeOpenPage();
        if (current.business != null) {
            try {
                if (current.sceneStarted)
                    current.business.stopSceneWithTemplateId(current.sceneId);
            } catch (RuntimeException | LinkageError ignored) {
                // A running node may reject stop; destory releases it regardless.
            }
            try {
                current.business.destory();
            } catch (RuntimeException | LinkageError ignored) {
                // Completion must still reach Dart even if the SDK is already closed.
            }
            current.business = null;
        }
        if (current.smsActivity != null && !current.smsActivity.isFinishing()) {
            current.smsActivity.finish();
            current.smsActivity.overridePendingTransition(0, 0);
        }
        current.smsActivity = null;
        current.smsView = null;
        current.smsSessionId = null;
        current.loadingShield = null;
        current.loadingButton = null;
        current.vendorLoginButton = null;
        current.numberPageRetained = false;
        if (activeSession == current)
            activeSession = null;
    }

    @Override
    public void onAttachedToActivity(ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onReattachedToActivityForConfigChanges(ActivityPluginBinding binding) {
        activity = binding.getActivity();
    }

    @Override
    public void onDetachedFromActivityForConfigChanges() {
        onDetachedFromActivity();
    }

    @Override
    public void onDetachedFromActivity() {
        fail(session, "cancelled", "已取消手机号认证", null);
        activity = null;
    }

    @Override
    public void onDetachedFromEngine(FlutterPluginBinding binding) {
        fail(session, "cancelled", "已取消手机号认证", null);
        channel.setMethodCallHandler(null);
        channel = null;
        context = null;
    }
}
