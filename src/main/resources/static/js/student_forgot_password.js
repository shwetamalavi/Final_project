/**
 * Student Mobile OTP Password Reset Modal Controller
 */
(function () {
    let fpCurrentStep = 1;
    let fpVerifiedToken = '';
    let fpCountdownTimer = null;
    let fpRemainingSeconds = 0;

    // Wraps MSG91's callback-style widget methods in a promise.
    function msg91(method, value) {
        return new Promise((resolve, reject) => {
            if (typeof window[method] !== 'function') {
                reject({ message: 'OTP service has not loaded. Refresh the page and try again.' });
                return;
            }
            const timer = setTimeout(() => reject({ message: 'OTP service did not respond.' }), 20000);
            window[method](value,
                (data) => { clearTimeout(timer); resolve(data); },
                (error) => { clearTimeout(timer); reject(error); });
        });
    }

    function el(id) {
        return document.getElementById(id);
    }

    function setFpAlert(tone, msg) {
        const box = el('fpAlertBox');
        if (!box) return;
        box.className = 'fp-alert';
        if (!msg) {
            box.textContent = '';
            return;
        }
        box.classList.add(tone || 'info');
        box.textContent = msg;
    }

    function stopFpCountdown() {
        if (fpCountdownTimer) {
            clearInterval(fpCountdownTimer);
            fpCountdownTimer = null;
        }
    }

    function updateCountdownUi() {
        const timerLabel = el('fpCountdownText');
        const resendBtn = el('fpResendOtpBtn');
        const mm = String(Math.floor(fpRemainingSeconds / 60)).padStart(2, '0');
        const ss = String(fpRemainingSeconds % 60).padStart(2, '0');
        if (timerLabel) {
            timerLabel.textContent = fpRemainingSeconds > 0
                ? 'OTP expires in ' + mm + ':' + ss
                : 'OTP expired — you can resend now';
            timerLabel.style.color = fpRemainingSeconds > 0 ? '#0266cc' : '#b91c1c';
        }
        if (resendBtn) {
            if (fpRemainingSeconds > 0) {
                resendBtn.disabled = true;
                resendBtn.textContent = 'Resend OTP (' + fpRemainingSeconds + 's)';
            } else {
                resendBtn.disabled = false;
                resendBtn.textContent = 'Resend OTP';
            }
        }
    }

    function startFpCountdown(seconds) {
        stopFpCountdown();
        fpRemainingSeconds = Math.max(0, Number(seconds) || 60);
        updateCountdownUi();
        if (fpRemainingSeconds <= 0) return;

        fpCountdownTimer = setInterval(() => {
            fpRemainingSeconds = Math.max(0, fpRemainingSeconds - 1);
            updateCountdownUi();
            if (fpRemainingSeconds <= 0) {
                stopFpCountdown();
            }
        }, 1000);
    }

    function showFpStep(step) {
        fpCurrentStep = step;
        [1, 2, 3, 4].forEach((n) => {
            const pane = el('fpStep' + n);
            if (pane) pane.style.display = (n === step) ? 'block' : 'none';
            const dot = el('fpDot' + n);
            if (dot) {
                dot.classList.toggle('active', n === step);
                dot.classList.toggle('done', n < step);
            }
        });

        const title = el('fpModalTitle');
        const sub = el('fpModalSubtitle');
        const avatar = el('fpModalAvatar');
        if (avatar) {
            avatar.classList.toggle('success', step === 4);
            avatar.innerHTML = step === 4
                ? '<i class="fa-solid fa-circle-check"></i>'
                : '<i class="fa-solid fa-key"></i>';
        }
        if (title && sub) {
            if (step === 1) {
                title.textContent = 'Reset Student Password';
                sub.textContent = 'Enter your registered 10-digit mobile number (+91) to receive an OTP.';
            } else if (step === 2) {
                title.textContent = 'Verify 6-Digit OTP';
                sub.textContent = 'Enter the 6-digit OTP sent to +91 ' + (el('fpPhoneInput')?.value.trim() || '') + '.';
            } else if (step === 3) {
                title.textContent = 'Create New Password';
                sub.textContent = 'Set a new password (minimum 6 characters) for your student account.';
            } else {
                title.textContent = 'Password Reset Complete';
                sub.textContent = 'Your student account password has been updated safely.';
            }
        }
    }

    window.openForgotPasswordModal = function (e) {
        if (e) e.preventDefault();
        const modal = el('forgotPasswordModal');
        if (!modal) return;
        stopFpCountdown();
        fpVerifiedToken = '';
        if (el('fpPhoneInput')) el('fpPhoneInput').value = '';
        if (el('fpUsnInput')) el('fpUsnInput').value = '';
        if (el('fpUsnGroup')) el('fpUsnGroup').style.display = 'none';
        if (el('fpOtpInput')) el('fpOtpInput').value = '';
        if (el('fpNewPassword')) el('fpNewPassword').value = '';
        if (el('fpConfirmPassword')) el('fpConfirmPassword').value = '';
        setFpAlert(null, '');
        showFpStep(1);
        modal.classList.add('open');
        modal.setAttribute('aria-hidden', 'false');
        setTimeout(() => { el('fpPhoneInput')?.focus(); }, 60);
    };

    window.closeForgotPasswordModal = function () {
        stopFpCountdown();
        fpVerifiedToken = '';
        const modal = el('forgotPasswordModal');
        if (modal) {
            modal.classList.remove('open');
            modal.setAttribute('aria-hidden', 'true');
        }
    };

    window.fpBackToPhoneStep = function () {
        stopFpCountdown();
        setFpAlert(null, '');
        showFpStep(1);
    };

    async function parseJsonResponse(resp) {
        const text = await resp.text();
        if (!text) return {};
        try {
            return JSON.parse(text);
        } catch (_) {
            const err = new Error('Server returned an unexpected response (HTTP ' + resp.status + ').');
            err.isNonJson = true;
            throw err;
        }
    }

    async function sendOtpInternal(isResend) {
        const phone = (el('fpPhoneInput')?.value || '').trim();
        const usnGroupVisible = el('fpUsnGroup') && el('fpUsnGroup').style.display !== 'none';
        const usn = usnGroupVisible ? (el('fpUsnInput')?.value || '').trim() : '';

        if (!/^\d{10}$/.test(phone.replace(/\D/g, '').slice(-10)) && phone.replace(/\D/g, '').length !== 10) {
            setFpAlert('error', 'Please enter a valid 10-digit mobile number.');
            return;
        }
        if (usnGroupVisible && !usn) {
            setFpAlert('error', 'Multiple student accounts share this number. Please enter your USN.');
            el('fpUsnInput')?.focus();
            return;
        }

        const btn = isResend ? el('fpResendOtpBtn') : el('fpSendOtpBtn');
        if (btn) btn.disabled = true;
        setFpAlert('info', isResend ? 'Resending OTP...' : 'Sending OTP...');

        try {
            const resp = await fetch('/forgot-password/send-otp', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ phone, usn })
            });
            const data = await parseJsonResponse(resp);

            if (data.requires_usn) {
                if (el('fpUsnGroup')) el('fpUsnGroup').style.display = 'block';
                setFpAlert('info', data.error || 'Multiple student accounts share this mobile number. Please enter your USN.');
                if (btn) btn.disabled = false;
                el('fpUsnInput')?.focus();
                return;
            }

            if (!resp.ok || !data.success) {
                setFpAlert('error', data.error || 'Unable to send OTP right now.');
                if (data.retry_after_seconds && fpCurrentStep === 2) {
                    startFpCountdown(Number(data.retry_after_seconds));
                } else if (btn) {
                    btn.disabled = false;
                }
                return;
            }

            try {
                if (isResend) {
                    try {
                        // '11' is MSG91's code for resending by SMS; fall back to sendOtp if widget session reset
                        await msg91('retryOtp', '11');
                    } catch (_) {
                        await msg91('sendOtp', data.identifier);
                    }
                } else {
                    await msg91('sendOtp', data.identifier);
                }
            } catch (error) {
                setFpAlert('error', 'Could not send OTP: ' + (error?.message || 'please try again.'));
                if (btn) btn.disabled = false;
                return;
            }

            if (el('fpOtpInput')) el('fpOtpInput').value = '';
            showFpStep(2);
            setFpAlert('info', 'OTP sent. Enter it within 60 seconds.');
            startFpCountdown(data.cooldown_seconds || 60);
            setTimeout(() => { el('fpOtpInput')?.focus(); }, 60);
        } catch (err) {
            setFpAlert('error', err?.isNonJson ? err.message : 'Network error while sending OTP. Please try again.');
            if (btn) btn.disabled = false;
        }
    }

    window.fpSendOtp = function () {
        sendOtpInternal(false);
    };

    window.fpResendOtp = function () {
        if (fpRemainingSeconds > 0) return;
        sendOtpInternal(true);
    };

    window.fpVerifyOtp = async function () {
        const phone = (el('fpPhoneInput')?.value || '').trim();
        const otp = (el('fpOtpInput')?.value || '').trim();
        if (!/^\d{6}$/.test(otp)) {
            setFpAlert('error', 'Please enter the 6-digit OTP.');
            return;
        }

        const btn = el('fpVerifyOtpBtn');
        if (btn) btn.disabled = true;
        setFpAlert('info', 'Verifying OTP...');

        let accessToken = '';
        try {
            accessToken = (await msg91('verifyOtp', otp))?.message || '';
        } catch (error) {
            setFpAlert('error', error?.message || 'Incorrect or expired OTP.');
            if (btn) btn.disabled = false;
            return;
        }

        try {
            const resp = await fetch('/forgot-password/verify-otp', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ phone, access_token: accessToken })
            });
            const data = await parseJsonResponse(resp);
            if (!resp.ok || !data.success || !data.reset_token) {
                setFpAlert('error', data.error || 'OTP verification failed.');
                if (btn) btn.disabled = false;
                return;
            }

            stopFpCountdown();
            fpVerifiedToken = data.reset_token;
            showFpStep(3);
            setFpAlert('success', data.message || 'OTP verified. Enter your new password.');
            if (btn) btn.disabled = false;
            setTimeout(() => { el('fpNewPassword')?.focus(); }, 60);
        } catch (err) {
            setFpAlert('error', err?.isNonJson ? err.message : 'Network error verifying OTP. Please try again.');
            if (btn) btn.disabled = false;
        }
    };

    window.fpResetPassword = async function () {
        const newPassword = el('fpNewPassword')?.value || '';
        const confirmPassword = el('fpConfirmPassword')?.value || '';
        if (newPassword.trim().length < 6) {
            setFpAlert('error', 'Password must be at least 6 characters long.');
            return;
        }
        if (newPassword.trim() !== confirmPassword.trim()) {
            setFpAlert('error', 'Passwords do not match.');
            return;
        }

        const btn = el('fpResetPasswordBtn');
        if (btn) btn.disabled = true;
        setFpAlert('info', 'Updating password...');

        try {
            const resp = await fetch('/forgot-password/reset', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    reset_token: fpVerifiedToken,
                    new_password: newPassword,
                    confirm_password: confirmPassword
                })
            });
            const data = await parseJsonResponse(resp);
            if (!resp.ok || !data.success) {
                setFpAlert('error', data.error || 'Could not reset password.');
                if (btn) btn.disabled = false;
                return;
            }

            fpVerifiedToken = '';
            showFpStep(4);
            setFpAlert('success', data.message || 'Password updated! You may now sign in.');
            if (btn) btn.disabled = false;
        } catch (err) {
            setFpAlert('error', err?.isNonJson ? err.message : 'Network error updating password. Please try again.');
            if (btn) btn.disabled = false;
        }
    };

    window.fpReturnToSignIn = function () {
        closeForgotPasswordModal();
        if (typeof selectRole === 'function') selectRole('student');
        const userField = el('username');
        const pwdField = el('password');
        if (userField) userField.value = '';
        if (pwdField) pwdField.value = '';
        userField?.focus();
        if (typeof showToast === 'function') {
            showToast('Password updated. Sign in with your student ID and new password.');
        }
    };

    document.addEventListener('keydown', (e) => {
        const modal = el('forgotPasswordModal');
        if (e.key === 'Escape' && modal && modal.classList.contains('open')) {
            closeForgotPasswordModal();
        }
    });
})();
