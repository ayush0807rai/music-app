import React, { useState, useEffect } from "react";
import { Capacitor } from "@capacitor/core";
import { App as CapApp } from "@capacitor/app";
import { supabase } from "./supabase";
import { Loader2, Music, Eye, EyeOff } from "lucide-react";

export default function Auth() {
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [loading, setLoading] = useState(false);
  const [isLogin, setIsLogin] = useState(true);
  const [isForgotPassword, setIsForgotPassword] = useState(false);
  
  const [focusedField, setFocusedField] = useState(null);

  useEffect(() => {
    const processAuthUrl = async (callbackUrl) => {
      if (!callbackUrl) return;
      if (!callbackUrl.includes('access_token=') && !callbackUrl.includes('code=') && !callbackUrl.includes('error=')) return;
      setLoading(true);
      try {
        const parsed = new URL(callbackUrl);
        const hashParams = new URLSearchParams(parsed.hash ? parsed.hash.replace(/^#/, '') : '');
        const queryParams = parsed.searchParams;

        const authErr = hashParams.get('error_description') || queryParams.get('error_description') || hashParams.get('error') || queryParams.get('error');
        if (authErr) throw new Error(authErr);

        const access_token = hashParams.get('access_token') || queryParams.get('access_token');
        const refresh_token = hashParams.get('refresh_token') || queryParams.get('refresh_token');
        const code = queryParams.get('code') || hashParams.get('code');

        if (access_token && refresh_token) {
          const { error } = await supabase.auth.setSession({ access_token, refresh_token });
          if (error) throw error;
        } else if (code) {
          const { error } = await supabase.auth.exchangeCodeForSession(code);
          if (error) throw error;
        }
      } catch (err) {
        alert(err?.error_description || err?.message || "Google sign-in failed.");
      } finally {
        setLoading(false);
      }
    };

    const handleOAuthCallback = (e) => processAuthUrl(e?.detail?.url);
    window.addEventListener('euphony-oauth-callback', handleOAuthCallback);

    let urlListener = null;
    let resumeListener = null;
    if (Capacitor.isNativePlatform()) {
      const pending = window.EuphonyNativeMedia?.consumePendingOAuthUrl?.();
      if (pending) processAuthUrl(pending);

      CapApp.addListener('appUrlOpen', ({ url }) => processAuthUrl(url)).then(l => { urlListener = l; }).catch(() => {});
      CapApp.addListener('resume', () => {
        const p = window.EuphonyNativeMedia?.consumePendingOAuthUrl?.();
        if (p) processAuthUrl(p);
      }).then(l => { resumeListener = l; }).catch(() => {});
    }

    return () => {
      window.removeEventListener('euphony-oauth-callback', handleOAuthCallback);
      urlListener?.remove?.();
      resumeListener?.remove?.();
    };
  }, []);

  const handleAuth = async (e) => {
    e.preventDefault();
    setLoading(true);
    try {
      if (isForgotPassword) {
        const { error } = await supabase.auth.resetPasswordForEmail(email, {
          redirectTo: Capacitor.isNativePlatform() ? 'com.ayush.euphony://auth-callback' : window.location.origin
        });
        if (error) throw error;
        alert("Password reset link sent! Check your email.");
        setIsForgotPassword(false);
      } else if (isLogin) {
        const { error } = await supabase.auth.signInWithPassword({ email, password });
        if (error) throw error;
      } else {
        const { error } = await supabase.auth.signUp({ email, password });
        if (error) throw error;
        alert("Success! Please check your email inbox for a verification link.");
      }
    } catch (error) {
      alert(error.error_description || error.message);
    } finally {
      setLoading(false);
    }
  };

  const handleGoogleLogin = async () => {
    try {
      if (Capacitor.isNativePlatform()) {
        setLoading(true);
        const { data, error } = await supabase.auth.signInWithOAuth({
          provider: 'google',
          options: {
            redirectTo: 'com.ayush.euphony://auth-callback',
            skipBrowserRedirect: true,
            queryParams: {
              prompt: 'select_account'
            }
          }
        });
        if (error) throw error;
        if (data?.url && window.EuphonyNativeMedia?.openAuthTab) {
          window.EuphonyNativeMedia.openAuthTab(data.url);
        } else if (data?.url) {
          window.location.href = data.url;
        }
        setLoading(false);
        return;
      }

      const { error } = await supabase.auth.signInWithOAuth({
        provider: 'google',
        options: {
          redirectTo: window.location.origin,
          queryParams: {
            prompt: 'select_account'
          }
        }
      });
      if (error) throw error;
    } catch (error) {
      setLoading(false);
      alert(error.error_description || error.message);
    }
  };

  const APPLE_RED = "#FA243C";

  return (
    <div style={{ display: "flex", flexDirection: "column", alignItems: "center", height: "100dvh", minHeight: "100vh", width: "100%", overflowY: "auto", overflowX: "hidden", WebkitOverflowScrolling: "touch", padding: "24px 16px 40px 16px", background: "#000000", color: "#fff", fontFamily: "-apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif", boxSizing: "border-box" }}>
      <style>{`
        body, html, #root { margin: 0 !important; padding: 0 !important; width: 100% !important; min-height: 100% !important; height: auto !important; max-width: none !important; border: none !important; background: #000000 !important; overflow-x: hidden !important; overflow-y: auto !important; -webkit-overflow-scrolling: touch; }
        * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; outline: none; -webkit-user-select: none; user-select: none; }
        input { -webkit-user-select: auto; user-select: auto; }
      `}</style>
      <div style={{ margin: "auto 0", padding: "20px", width: "100%", maxWidth: "400px", display: "flex", flexDirection: "column", alignItems: "center", flexShrink: 0 }}>
        
        <img src="/logo.png" alt="Euphony Logo" style={{ width: "68px", height: "68px", marginBottom: "20px", borderRadius: "16px", border: "2px solid rgba(255, 255, 255, 0.4)" }} />
        
        <h1 style={{ textAlign: "center", margin: "0 0 8px 0", color: "#FFFFFF", fontSize: "24px", fontWeight: "600" }}>
          {isForgotPassword ? "Reset Password" : isLogin ? "Enter Your Password" : "Create Account"}
        </h1>
        <h2 style={{ textAlign: "center", margin: "0 0 24px 0", fontSize: "15px", color: "#a1a1a6", fontWeight: "normal", lineHeight: "1.4" }}>
          {isForgotPassword 
            ? "Enter your email to receive a password reset link." 
            : isLogin 
              ? "You have a Euphony Account associated with this email." 
              : "Sign up to start listening to your favorite music."}
        </h2>

        <form onSubmit={handleAuth} style={{ width: "100%", display: "flex", flexDirection: "column", gap: "16px" }}>
          
          <div style={{ border: "1px solid #333", borderRadius: "12px", background: "#1C1C1E", overflow: "hidden" }}>
            <div style={{ position: "relative", border: focusedField === 'email' ? `2px solid ${APPLE_RED}` : "2px solid transparent", borderRadius: focusedField === 'email' ? "12px" : "0", zIndex: focusedField === 'email' ? 10 : 1, transition: "border 0.2s ease" }}>
              <input
                type="email"
                placeholder="Email"
                value={email}
                required
                onFocus={() => setFocusedField('email')}
                onBlur={() => setFocusedField(null)}
                onChange={(e) => setEmail(e.target.value)}
                style={{ width: "100%", padding: "16px", background: "transparent", border: "none", color: "white", outline: "none", boxSizing: "border-box", fontSize: "16px" }}
              />
            </div>
            
            {!isForgotPassword && (
              <>
                <div style={{ height: "1px", background: "#333", marginLeft: "16px", display: focusedField === 'email' || focusedField === 'password' ? 'none' : 'block' }} />
                <div style={{ position: "relative", border: focusedField === 'password' ? `2px solid ${APPLE_RED}` : "2px solid transparent", borderRadius: focusedField === 'password' ? "12px" : "0", zIndex: focusedField === 'password' ? 10 : 1, transition: "border 0.2s ease", marginTop: focusedField === 'password' ? "-2px" : "0", display: "flex", alignItems: "center" }}>
                  <input
                    type={showPassword ? "text" : "password"}
                    placeholder="Password"
                    value={password}
                    required
                    onFocus={() => setFocusedField('password')}
                    onBlur={() => setFocusedField(null)}
                    onChange={(e) => setPassword(e.target.value)}
                    style={{ width: "100%", padding: "16px 48px 16px 16px", background: "transparent", border: "none", color: "white", outline: "none", boxSizing: "border-box", fontSize: "16px" }}
                  />
                  <button
                    type="button"
                    onMouseDown={(e) => e.preventDefault()}
                    onClick={() => setShowPassword(prev => !prev)}
                    aria-label={showPassword ? "Hide password" : "Show password"}
                    title={showPassword ? "Hide password" : "Show password"}
                    style={{
                      position: "absolute",
                      right: "10px",
                      top: "50%",
                      transform: "translateY(-50%)",
                      background: "transparent",
                      border: "none",
                      padding: "6px",
                      display: "flex",
                      alignItems: "center",
                      justifyContent: "center",
                      cursor: "pointer",
                      color: showPassword ? "#FFFFFF" : "#a1a1a6",
                      borderRadius: "8px",
                      transition: "color 0.2s ease, opacity 0.2s ease"
                    }}
                  >
                    {showPassword ? <EyeOff size={19} strokeWidth={1.8} /> : <Eye size={19} strokeWidth={1.8} />}
                  </button>
                </div>
              </>
            )}
          </div>

          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginTop: "4px" }}>
            {!isForgotPassword && isLogin ? (
              <p style={{ margin: 0, color: APPLE_RED, fontSize: "14px", cursor: "pointer", display: "flex", alignItems: "center", gap: "4px" }} onClick={() => setIsForgotPassword(true)}>
                Forgotten your password? <span style={{ fontSize: "16px" }}>↗</span>
              </p>
            ) : (
              <div />
            )}
            
            <p style={{ margin: 0, color: "#a1a1a6", fontSize: "14px", cursor: "pointer" }} onClick={() => { setIsForgotPassword(false); setIsLogin(!isLogin); }}>
              {isLogin ? "Need an account?" : "Already have an account?"}
            </p>
          </div>

          <button type="submit" disabled={loading} style={{ marginTop: "20px", padding: "15px", borderRadius: "12px", background: APPLE_RED, color: "#FFFFFF", fontWeight: "bold", fontSize: "16px", border: "none", cursor: loading ? "not-allowed" : "pointer", display: "flex", justifyContent: "center", alignItems: "center", gap: "8px", opacity: loading || (!email || (!isForgotPassword && !password)) ? 0.5 : 1, transition: "opacity 0.2s" }}>
            {loading && <Loader2 size={18} className="animate-spin" />}
            {isForgotPassword ? "Send Reset Link" : isLogin ? "Sign In" : "Sign Up"}
          </button>
        </form>

        {!isForgotPassword && (
          <>
            <div style={{ display: "flex", alignItems: "center", margin: "24px 0 20px 0", width: "100%" }}>
              <div style={{ flex: 1, height: "1px", background: "#333" }}></div>
              <span style={{ margin: "0 10px", color: "#86868b", fontSize: "14px" }}>or</span>
              <div style={{ flex: 1, height: "1px", background: "#333" }}></div>
            </div>

            <button 
              onClick={handleGoogleLogin} 
              style={{ width: "100%", padding: "16px", borderRadius: "12px", background: "#1C1C1E", border: "none", color: "white", fontWeight: "bold", fontSize: "16px", cursor: "pointer", display: "flex", justifyContent: "center", alignItems: "center", gap: "12px", transition: "background 0.2s" }}
              onMouseOver={(e) => e.target.style.background = "#2C2C2E"}
              onMouseOut={(e) => e.target.style.background = "#1C1C1E"}
            >
              <svg width="20" height="20" viewBox="0 0 24 24" xmlns="http://www.w3.org/2000/svg">
                <path d="M22.56 12.25c0-.78-.07-1.53-.2-2.25H12v4.26h5.92c-.26 1.37-1.04 2.53-2.21 3.31v2.77h3.57c2.08-1.92 3.28-4.74 3.28-8.09z" fill="#4285F4"/>
                <path d="M12 23c2.97 0 5.46-.98 7.28-2.66l-3.57-2.77c-.98.66-2.23 1.06-3.71 1.06-2.86 0-5.29-1.93-6.16-4.53H2.18v2.84C3.99 20.53 7.7 23 12 23z" fill="#34A853"/>
                <path d="M5.84 14.09c-.22-.66-.35-1.36-.35-2.09s.13-1.43.35-2.09V7.07H2.18C1.43 8.55 1 10.22 1 12s.43 3.45 1.18 4.93l2.85-2.22.81-.62z" fill="#FBBC05"/>
                <path d="M12 5.38c1.62 0 3.06.56 4.21 1.64l3.15-3.15C17.45 2.09 14.97 1 12 1 7.7 1 3.99 3.47 2.18 7.07l3.66 2.84c.87-2.6 3.3-4.53 6.16-4.53z" fill="#EA4335"/>
              </svg>
              Continue with Google
            </button>
          </>
        )}
      </div>
    </div>
  );
}
