"use strict";

const form = document.querySelector("#reset-form");
const password = document.querySelector("#new-password");
const confirmation = document.querySelector("#confirm-password");
const button = document.querySelector("#reset-button");
const statusLine = document.querySelector("#reset-status");
const token = new URLSearchParams(window.location.hash.slice(1)).get("token");
window.history.replaceState(null, "", window.location.pathname);

if (!token || !/^[A-Za-z0-9_-]{43}$/.test(token)) {
  statusLine.textContent = "缺少有效的重設連結，請從驗證信重新開啟。";
} else {
  password.disabled = false;
  confirmation.disabled = false;
  button.disabled = false;
  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (!/^(?=.*[A-Za-z])(?=.*[0-9])[A-Za-z0-9]{8,16}$/.test(password.value)) {
      statusLine.textContent = "密碼須為 8 至 16 碼英數混合。";
      return;
    }
    if (password.value !== confirmation.value) {
      statusLine.textContent = "兩次輸入的密碼不一致。";
      return;
    }

    button.disabled = true;
    statusLine.textContent = "正在重設密碼…";
    try {
      const response = await fetch("/api/reset-password", {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({token, newPassword: password.value}),
        cache: "no-store"
      });
      if (response.ok || response.status === 400) {
        const result = await response.json();
        form.reset();
        form.hidden = true;
        document.querySelector("#password-rule").hidden = true;
        statusLine.textContent = result.message;
        return;
      }
      throw new Error("password reset request failed");
    } catch {
      statusLine.textContent = "暫時無法確認結果。請重試，或先用新密碼嘗試登入。";
      button.disabled = false;
    }
  });
}
