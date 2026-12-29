"use strict";

const button = document.querySelector("#confirm-verification");
const statusLine = document.querySelector("#verification-status");
const token = new URLSearchParams(window.location.hash.slice(1)).get("token");
window.history.replaceState(null, "", window.location.pathname);

if (!token || !/^[A-Za-z0-9_-]{43}$/.test(token)) {
  statusLine.textContent = "缺少有效的驗證連結，請從驗證信重新開啟。";
} else {
  button.disabled = false;
  button.addEventListener("click", async () => {
    button.disabled = true;
    statusLine.textContent = "正在驗證信箱…";
    try {
      const response = await fetch("/api/verify", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({token}),
        cache: "no-store"
      });
      if (response.ok) {
        const result = await response.json();
        statusLine.textContent = result.message;
      } else if (response.status === 400) {
        statusLine.textContent = "驗證連結無效、已到期或已使用。請確認是否已驗證，或重新申請驗證信。";
      } else {
        throw new Error("verification request failed");
      }
    } catch {
      statusLine.textContent = "暫時無法確認驗證結果，請重試。如連結已使用，可先嘗試登入。";
      button.disabled = false;
    }
  });
}
