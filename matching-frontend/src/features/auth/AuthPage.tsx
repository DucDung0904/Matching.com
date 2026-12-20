import React, { useEffect, useState } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import {
  loginSchema,
  LoginFormValues,
  registerSchema,
  RegisterFormValues,
} from './authSchemas';
import { loginApi, registerApi } from './authApi';
import { useAuthStore } from './authStore';
import { extractApiErrorMessage } from '../../shared/api/httpClient';
import { ENV } from '../../shared/config/env';
import { useThemeStore } from '../../shared/theme/themeStore';

interface AuthPageProps {
  mode: 'login' | 'register';
}

const REMEMBERED_USERNAME_KEY = 'MATCHING_REMEMBERED_USERNAME';

function readRememberedUsername(): string {
  try {
    return localStorage.getItem(REMEMBERED_USERNAME_KEY) || '';
  } catch {
    return '';
  }
}

export const AuthPage: React.FC<AuthPageProps> = ({ mode }) => {
  const navigate = useNavigate();
  const setSession = useAuthStore((s) => s.setSession);
  const cycleThemeMode = useThemeStore((s) => s.cycleMode);
  const isDarkResolved = useThemeStore((s) => s.isDarkResolved);
  const syncViewportTheme = useThemeStore((s) => s.syncViewportTheme);

  const [serverError, setServerError] = useState<string>('');
  const [showPassword, setShowPassword] = useState<boolean>(false);
  const [rememberDevice, setRememberDevice] = useState<boolean>(true);
  const [showOptionalRegFields, setShowOptionalRegFields] = useState<boolean>(false);
  const [cloudWakeState, setCloudWakeState] = useState<'idle' | 'waking' | 'ready'>('idle');
  const [policyModal, setPolicyModal] = useState<'terms' | 'safety' | null>(null);

  useEffect(() => {
    syncViewportTheme();
  }, [syncViewportTheme]);

  useEffect(() => {
    const apiBase = ENV.API_BASE_URL;
    if (!apiBase.startsWith('https://')) return;
    const healthUrl = `${apiBase.replace(/\/api\/?$/, '')}/actuator/health`;
    let cancelled = false;
    setCloudWakeState('waking');
    fetch(healthUrl, { mode: 'cors' })
      .then((r) => {
        if (!cancelled && r.ok) setCloudWakeState('ready');
      })
      .catch(() => {
        if (!cancelled) setCloudWakeState('waking');
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    setServerError('');
    setShowPassword(false);
  }, [mode]);

  const loginForm = useForm<LoginFormValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: {
      username: readRememberedUsername(),
      password: '',
    },
  });

  const registerForm = useForm<RegisterFormValues>({
    resolver: zodResolver(registerSchema),
    defaultValues: {
      username: '',
      email: '',
      password: '',
      displayName: '',
      age: 22,
      gender: 'MALE',
      interestedIn: 'ALL',
      interests: '',
      bio: '',
      avatarUrl: '',
    },
  });

  const onLoginSubmit = async (values: LoginFormValues) => {
    setServerError('');
    try {
      const auth = await loginApi(values);
      try {
        if (rememberDevice) {
          localStorage.setItem(REMEMBERED_USERNAME_KEY, values.username.trim());
        } else {
          localStorage.removeItem(REMEMBERED_USERNAME_KEY);
        }
      } catch {
        // Bỏ qua nếu trình duyệt chặn localStorage
      }
      setSession(auth);
      navigate('/today', { replace: true });
    } catch (err) {
      setServerError(extractApiErrorMessage(err, 'Sai tên đăng nhập hoặc mật khẩu'));
    }
  };

  const onRegisterSubmit = async (values: RegisterFormValues) => {
    setServerError('');
    try {
      const auth = await registerApi(values);
      try {
        localStorage.setItem(REMEMBERED_USERNAME_KEY, values.username.trim());
      } catch {
        // Bỏ qua nếu trình duyệt chặn localStorage
      }
      setSession(auth);
      navigate('/today', { replace: true });
    } catch (err) {
      setServerError(
        extractApiErrorMessage(err, 'Không thể tạo tài khoản, vui lòng kiểm tra lại thông tin')
      );
    }
  };

  const isLogin = mode === 'login';

  return (
    <main className="w-full min-h-screen bg-surface text-on-surface flex flex-col justify-center items-center px-4 sm:px-6 py-8 sm:py-12 pt-safe pb-safe relative overflow-x-hidden">
      {/* Subtle top-right theme toggle */}
      <div className="fixed top-4 right-4 sm:top-6 sm:right-6 z-20">
        <button
          type="button"
          onClick={cycleThemeMode}
          aria-label="Đổi chế độ Sáng/Tối"
          className="h-11 px-4 rounded-full bg-surface-container-lowest/90 backdrop-blur-md hover:bg-surface-container-low border border-outline-variant/45 shadow-sm flex items-center gap-2 font-label-md text-label-md text-on-surface-variant hover:text-on-surface transition-colors"
        >
          <span className="material-symbols-outlined text-[19px]">
            {isDarkResolved ? 'dark_mode' : 'light_mode'}
          </span>
          <span className="hidden sm:inline">{isDarkResolved ? 'Chế độ tối' : 'Chế độ sáng'}</span>
        </button>
      </div>

      {/* Centered Minimalist Auth Card */}
      <section
        className={`w-full mx-auto bg-surface-container-lowest rounded-[32px] shadow-editorial-hover border border-outline-variant/30 p-7 sm:p-10 transition-all duration-300 animate-fade-up ${
          isLogin ? 'max-w-[460px]' : 'max-w-[540px]'
        }`}
      >
        {/* Brand Lockup & Greeting */}
        <div className="flex flex-col items-center text-center mb-7">
          <div className="flex items-center gap-2.5 mb-4">
            <div className="w-11 h-11 rounded-full bg-primary-container text-on-primary-container flex items-center justify-center shadow-md">
              <span className="material-symbols-outlined text-[24px]">all_inclusive</span>
            </div>
            <span className="font-serif text-[26px] font-semibold tracking-tight text-primary-container dark:text-primary">
              matching.com
            </span>
          </div>

          <h1 className="font-serif text-[28px] sm:text-[32px] leading-tight font-semibold text-on-surface">
            {isLogin ? 'Chào mừng bạn trở lại' : 'Tạo tài khoản mới'}
          </h1>
          <p className="font-body-md text-[15px] text-on-surface-variant mt-1.5 max-w-sm">
            {isLogin
              ? 'Đăng nhập để tiếp tục hành trình kết nối chân thành'
              : 'Điền thông tin cơ bản để bắt đầu kết nối trên matching.com'}
          </p>
        </div>

        {/* Large, Clear Segmented Mode Switcher */}
        <div className="p-1.5 bg-surface-container-low rounded-full grid grid-cols-2 gap-1.5 mb-7 border border-outline-variant/35">
          <Link
            to="/login"
            onClick={() => setServerError('')}
            className={`min-h-[50px] py-2.5 px-4 rounded-full text-center text-[15px] font-bold flex items-center justify-center transition-all ${
              isLogin
                ? 'bg-primary-container text-on-primary-container shadow-md'
                : 'text-on-surface-variant hover:text-on-surface hover:bg-surface-container/70'
            }`}
          >
            Đăng Nhập
          </Link>
          <Link
            to="/register"
            onClick={() => setServerError('')}
            className={`min-h-[50px] py-2.5 px-4 rounded-full text-center text-[15px] font-bold flex items-center justify-center transition-all ${
              !isLogin
                ? 'bg-primary-container text-on-primary-container shadow-md'
                : 'text-on-surface-variant hover:text-on-surface hover:bg-surface-container/70'
            }`}
          >
            Đăng Ký
          </Link>
        </div>

        {serverError && (
          <div className="mb-5 p-4 rounded-2xl bg-error-container/80 text-on-error-container font-label-md text-[14px] flex items-center gap-2.5 border border-error/25">
            <span className="material-symbols-outlined text-[20px] shrink-0">error</span>
            <span>{serverError}</span>
          </div>
        )}

        {isLogin ? (
          <form
            onSubmit={loginForm.handleSubmit(onLoginSubmit)}
            noValidate
            className="flex flex-col gap-5"
          >
            {/* Username */}
            <div>
              <label
                htmlFor="login-username"
                className="block text-[14px] font-semibold text-on-surface mb-2"
              >
                Tên đăng nhập
              </label>
              <div className="relative flex items-center">
                <span className="material-symbols-outlined absolute left-4 text-on-surface-variant text-[21px] pointer-events-none">
                  alternate_email
                </span>
                <input
                  id="login-username"
                  autoComplete="username"
                  placeholder="Nhập tên đăng nhập của bạn"
                  className="w-full min-h-[52px] pl-12 pr-5 py-3 rounded-full bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container shadow-sm transition-all"
                  {...loginForm.register('username')}
                />
              </div>
              {loginForm.formState.errors.username && (
                <span className="text-error text-[12.5px] font-semibold mt-1.5 block pl-2">
                  {loginForm.formState.errors.username.message}
                </span>
              )}
            </div>

            {/* Password */}
            <div>
              <label
                htmlFor="login-password"
                className="block text-[14px] font-semibold text-on-surface mb-2"
              >
                Mật khẩu
              </label>
              <div className="relative flex items-center">
                <span className="material-symbols-outlined absolute left-4 text-on-surface-variant text-[21px] pointer-events-none">
                  lock
                </span>
                <input
                  id="login-password"
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="current-password"
                  placeholder="Nhập mật khẩu an toàn"
                  className="w-full min-h-[52px] pl-12 pr-14 py-3 rounded-full bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container shadow-sm transition-all"
                  {...loginForm.register('password')}
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((v) => !v)}
                  aria-label="Hiện hoặc ẩn mật khẩu"
                  className="absolute right-2 w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:text-on-surface hover:bg-surface-container-low transition-colors"
                >
                  <span className="material-symbols-outlined text-[21px]">
                    {showPassword ? 'visibility_off' : 'visibility'}
                  </span>
                </button>
              </div>
              {loginForm.formState.errors.password && (
                <span className="text-error text-[12.5px] font-semibold mt-1.5 block pl-2">
                  {loginForm.formState.errors.password.message}
                </span>
              )}
            </div>

            {/* Remember Username */}
            <label className="inline-flex items-center gap-2.5 cursor-pointer select-none pt-0.5">
              <input
                type="checkbox"
                checked={rememberDevice}
                onChange={(e) => setRememberDevice(e.target.checked)}
                className="w-[18px] h-[18px] rounded accent-primary-container cursor-pointer"
              />
              <span className="text-[14px] text-on-surface-variant">
                Ghi nhớ tên đăng nhập trên thiết bị này
              </span>
            </label>

            {/* Primary CTA Button - Large & Bold */}
            <button
              type="submit"
              disabled={loginForm.formState.isSubmitting}
              className="w-full min-h-[56px] mt-1 py-4 px-7 rounded-full bg-primary-container hover:bg-primary text-on-primary-container text-[16px] font-bold tracking-wide shadow-[0_10px_24px_-6px_rgba(37,99,235,0.45)] hover:shadow-[0_14px_28px_-6px_rgba(37,99,235,0.55)] flex items-center justify-center gap-2.5 transition-all active:scale-[0.99] disabled:opacity-60 group"
            >
              <span>
                {loginForm.formState.isSubmitting
                  ? 'Đang xác thực...'
                  : 'Đăng Nhập Vào matching.com'}
              </span>
              <span className="material-symbols-outlined text-[22px] group-hover:translate-x-1 transition-transform">
                arrow_forward
              </span>
            </button>
          </form>
        ) : (
          <form
            onSubmit={registerForm.handleSubmit(onRegisterSubmit)}
            noValidate
            className="flex flex-col gap-4"
          >
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
              <div>
                <label
                  htmlFor="reg-username"
                  className="block text-[14px] font-semibold text-on-surface mb-1.5"
                >
                  Tên đăng nhập *
                </label>
                <input
                  id="reg-username"
                  autoComplete="username"
                  placeholder="3 – 50 ký tự"
                  className="w-full min-h-[50px] px-4 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('username')}
                />
                {registerForm.formState.errors.username && (
                  <span className="text-error text-[12.5px] font-semibold mt-1 block">
                    {registerForm.formState.errors.username.message}
                  </span>
                )}
              </div>

              <div>
                <label
                  htmlFor="reg-email"
                  className="block text-[14px] font-semibold text-on-surface mb-1.5"
                >
                  Email *
                </label>
                <input
                  id="reg-email"
                  type="email"
                  maxLength={100}
                  autoComplete="email"
                  placeholder="name@example.com"
                  className="w-full min-h-[50px] px-4 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('email')}
                />
                {registerForm.formState.errors.email && (
                  <span className="text-error text-[12.5px] font-semibold mt-1 block">
                    {registerForm.formState.errors.email.message}
                  </span>
                )}
              </div>
            </div>

            <div>
              <label
                htmlFor="reg-displayName"
                className="block text-[14px] font-semibold text-on-surface mb-1.5"
              >
                Họ tên hiển thị *
              </label>
              <input
                id="reg-displayName"
                placeholder="Tên sẽ hiển thị trên hồ sơ của bạn"
                className="w-full min-h-[50px] px-4 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                {...registerForm.register('displayName')}
              />
              {registerForm.formState.errors.displayName && (
                <span className="text-error text-[12.5px] font-semibold mt-1 block">
                  {registerForm.formState.errors.displayName.message}
                </span>
              )}
            </div>

            <div className="grid grid-cols-3 gap-3">
              <div>
                <label
                  htmlFor="reg-age"
                  className="block text-[14px] font-semibold text-on-surface mb-1.5"
                >
                  Tuổi *
                </label>
                <input
                  id="reg-age"
                  type="number"
                  min={18}
                  max={99}
                  className="w-full min-h-[50px] px-3.5 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('age', { valueAsNumber: true })}
                />
                {registerForm.formState.errors.age && (
                  <span className="text-error text-[12px] font-semibold mt-1 block">
                    {registerForm.formState.errors.age.message}
                  </span>
                )}
              </div>

              <div>
                <label
                  htmlFor="reg-gender"
                  className="block text-[14px] font-semibold text-on-surface mb-1.5"
                >
                  Giới tính *
                </label>
                <select
                  id="reg-gender"
                  className="w-full min-h-[50px] px-3 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('gender')}
                >
                  <option value="MALE">Nam</option>
                  <option value="FEMALE">Nữ</option>
                  <option value="OTHER">Khác</option>
                </select>
              </div>

              <div>
                <label
                  htmlFor="reg-interestedIn"
                  className="block text-[14px] font-semibold text-on-surface mb-1.5"
                >
                  Quan tâm *
                </label>
                <select
                  id="reg-interestedIn"
                  className="w-full min-h-[50px] px-3 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('interestedIn')}
                >
                  <option value="ALL">Tất cả</option>
                  <option value="FEMALE">Nữ</option>
                  <option value="MALE">Nam</option>
                </select>
              </div>
            </div>

            <div>
              <label
                htmlFor="reg-password"
                className="block text-[14px] font-semibold text-on-surface mb-1.5"
              >
                Mật khẩu (tối thiểu 4 ký tự) *
              </label>
              <div className="relative flex items-center">
                <input
                  id="reg-password"
                  type={showPassword ? 'text' : 'password'}
                  maxLength={72}
                  autoComplete="new-password"
                  placeholder="Tạo mật khẩu an toàn"
                  className="w-full min-h-[50px] pl-4 pr-14 py-3 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container focus:border-primary-container transition-all"
                  {...registerForm.register('password')}
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((v) => !v)}
                  aria-label="Hiện hoặc ẩn mật khẩu"
                  className="absolute right-2 w-10 h-10 rounded-full flex items-center justify-center text-on-surface-variant hover:text-on-surface hover:bg-surface-container-low transition-colors"
                >
                  <span className="material-symbols-outlined text-[21px]">
                    {showPassword ? 'visibility_off' : 'visibility'}
                  </span>
                </button>
              </div>
              {registerForm.formState.errors.password && (
                <span className="text-error text-[12.5px] font-semibold mt-1 block">
                  {registerForm.formState.errors.password.message}
                </span>
              )}
            </div>

            {/* Collapsible Optional Profile Fields to keep Register minimalist */}
            <div>
              <button
                type="button"
                onClick={() => setShowOptionalRegFields((v) => !v)}
                className="inline-flex items-center gap-1.5 text-[14px] font-semibold text-primary-container dark:text-primary hover:underline py-1"
              >
                <span className="material-symbols-outlined text-[19px]">
                  {showOptionalRegFields ? 'expand_less' : 'add_circle_outline'}
                </span>
                <span>
                  {showOptionalRegFields
                    ? 'Ẩn thông tin bổ sung'
                    : 'Thêm sở thích & lời giới thiệu (không bắt buộc)'}
                </span>
              </button>

              {showOptionalRegFields && (
                <div className="mt-3 space-y-3.5 animate-fade-up">
                  <div>
                    <label
                      htmlFor="reg-interests"
                      className="block text-[14px] font-semibold text-on-surface mb-1.5"
                    >
                      Sở thích (phân cách bằng dấu phẩy)
                    </label>
                    <input
                      id="reg-interests"
                      placeholder="VD: Cà phê, Âm nhạc, Du lịch, Nhiếp ảnh"
                      className="w-full min-h-[48px] px-4 py-2.5 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container"
                      {...registerForm.register('interests')}
                    />
                  </div>

                  <div>
                    <label
                      htmlFor="reg-bio"
                      className="block text-[14px] font-semibold text-on-surface mb-1.5"
                    >
                      Đôi lời giới thiệu
                    </label>
                    <input
                      id="reg-bio"
                      placeholder="Chia sẻ ngắn gọn về bản thân bạn..."
                      className="w-full min-h-[48px] px-4 py-2.5 rounded-2xl bg-surface-container-lowest dark:bg-surface-container-low border border-outline-variant/75 text-[15px] text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container"
                      {...registerForm.register('bio')}
                    />
                  </div>
                </div>
              )}
            </div>

            {/* Primary Register CTA Button - Large & Bold */}
            <button
              type="submit"
              disabled={registerForm.formState.isSubmitting}
              className="w-full min-h-[56px] mt-2 py-4 px-7 rounded-full bg-primary-container hover:bg-primary text-on-primary-container text-[16px] font-bold tracking-wide shadow-[0_10px_24px_-6px_rgba(37,99,235,0.45)] hover:shadow-[0_14px_28px_-6px_rgba(37,99,235,0.55)] flex items-center justify-center gap-2.5 transition-all active:scale-[0.99] disabled:opacity-60 group"
            >
              <span>
                {registerForm.formState.isSubmitting
                  ? 'Đang khởi tạo tài khoản...'
                  : 'Tạo Tài Khoản matching.com'}
              </span>
              <span className="material-symbols-outlined text-[22px] group-hover:translate-x-1 transition-transform">
                arrow_forward
              </span>
            </button>
          </form>
        )}

        {/* Secondary Switch Action */}
        <div className="mt-6 text-center">
          <p className="text-[14.5px] text-on-surface-variant">
            {isLogin ? 'Chưa có tài khoản?' : 'Đã có tài khoản?'}
            <Link
              to={isLogin ? '/register' : '/login'}
              onClick={() => setServerError('')}
              className="ml-1.5 font-bold text-primary-container dark:text-primary hover:underline"
            >
              {isLogin ? 'Tạo tài khoản mới' : 'Đăng nhập ngay'}
            </Link>
          </p>
        </div>

        {cloudWakeState !== 'idle' && (
          <div className="mt-4 flex items-center justify-center gap-2 text-[12.5px] font-medium text-on-surface-variant">
            <span
              className={`w-2 h-2 rounded-full ${
                cloudWakeState === 'ready' ? 'bg-emerald-500' : 'bg-amber-500 animate-pulse'
              }`}
            />
            <span>
              {cloudWakeState === 'ready'
                ? 'Máy chủ Cloud đã sẵn sàng'
                : 'Đang đánh thức máy chủ Cloud miễn phí...'}
            </span>
          </div>
        )}

        {/* Minimal Safety Assurance Card */}
        <div className="mt-5 p-4 rounded-2xl bg-surface-container-low border border-outline-variant/25 flex items-start gap-2.5">
          <span className="material-symbols-outlined text-primary-container dark:text-primary text-[19px] shrink-0 mt-0.5">
            shield
          </span>
          <p className="text-[13px] leading-relaxed text-on-surface-variant">
            Bằng việc tiếp tục, bạn đồng ý với{' '}
            <button
              type="button"
              onClick={() => setPolicyModal('terms')}
              className="text-primary-container dark:text-primary font-semibold hover:underline"
            >
              Điều khoản dịch vụ
            </button>{' '}
            và{' '}
            <button
              type="button"
              onClick={() => setPolicyModal('safety')}
              className="text-primary-container dark:text-primary font-semibold hover:underline"
            >
              Tiêu chuẩn an toàn hẹn hò
            </button>{' '}
            của matching.com. Thông tin cá nhân của bạn luôn được bảo mật tuyệt đối.
          </p>
        </div>
      </section>

      {policyModal && (
        <div
          className="fixed inset-0 z-50 bg-black/50 backdrop-blur-sm flex items-center justify-center p-4"
          onClick={() => setPolicyModal(null)}
        >
          <div
            className="w-full max-w-md bg-surface-container-lowest rounded-3xl p-6 shadow-2xl border border-outline-variant/40 space-y-3"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between">
              <h3 className="font-headline-sm text-headline-sm text-on-surface">
                {policyModal === 'terms'
                  ? 'Điều Khoản Dịch Vụ matching.com'
                  : 'Tiêu Chuẩn An Toàn Hẹn Hò'}
              </h3>
              <button
                type="button"
                onClick={() => setPolicyModal(null)}
                className="w-8 h-8 rounded-full bg-surface-container-low flex items-center justify-center text-on-surface-variant hover:text-on-surface"
              >
                ✕
              </button>
            </div>
            <div className="text-body-sm text-on-surface-variant space-y-2 leading-relaxed">
              {policyModal === 'terms' ? (
                <>
                  <p>1. Người dùng cam kết đủ 18 tuổi trở lên và cung cấp thông tin trung thực.</p>
                  <p>2. Tin nhắn P2P được ưu tiên lưu cục bộ trên thiết bị và đồng bộ có thời hạn 90 ngày trên máy chủ khi sử dụng Cloud Relay.</p>
                  <p>3. Bạn có quyền hủy ghép đôi hoặc xóa vĩnh viễn tài khoản và toàn bộ lịch sử trò chuyện bất kỳ lúc nào.</p>
                </>
              ) : (
                <>
                  <p>1. Tôn trọng đối phương, nghiêm cấm quấy rối, lừa đảo hoặc gửi nội dung vi phạm pháp luật.</p>
                  <p>2. Hệ thống hỗ trợ Chặn và Báo cáo hai chiều: hai bên sẽ ngừng hiển thị và ngắt toàn bộ kênh trò chuyện ngay lập tức.</p>
                  <p>3. Không chia sẻ thông tin tài chính hay mật khẩu cá nhân qua khung trò chuyện.</p>
                </>
              )}
            </div>
            <button
              type="button"
              onClick={() => setPolicyModal(null)}
              className="w-full min-h-[44px] rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md"
            >
              Đã hiểu
            </button>
          </div>
        </div>
      )}
    </main>
  );
};
