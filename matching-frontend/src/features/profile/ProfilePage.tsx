import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  getMyExtendedProfileApi,
  getProfileCatalogApi,
  updateMyExtendedProfileApi,
} from './profileApi';
import { getMyMatchesApi } from '../matches/matchesApi';
import { getMyBlockedUsersApi, unblockUserApi } from '../safety/safetyApi';
import {
  Gender,
  QuestionAnswerDto,
  RelationshipGoal,
  UpdateExtendedProfileRequest,
} from '../../shared/api/types';
import { useAuthStore } from '../auth/authStore';
import { useP2PStore } from '../chat/p2pStore';
import { deleteMyAccountApi } from '../chat/chatHistoryApi';
import { AvatarFrame } from '../../shared/ui/AvatarFrame';
import {
  AVATAR_CATEGORY_TABS,
  AVATAR_PRESETS,
  AvatarCategory,
  pickRandomAvatarPreset,
} from '../../shared/config/avatarPresets';
import { extractApiErrorMessage } from '../../shared/api/httpClient';

type ProfileTab = 'showcase' | 'edit';

const IMPORTANCE_OPTIONS = [
  { value: 1, label: 'Ít quan trọng (1x)', short: '1x' },
  { value: 2, label: 'Quan trọng (2x)', short: '2x' },
  { value: 3, label: 'Rất quan trọng (3x)', short: '3x' },
];

const DEFAULT_GOALS: { code: RelationshipGoal; labelVi: string; icon: string; desc: string }[] = [
  {
    code: 'SERIOUS_DATING',
    labelVi: 'Hẹn hò nghiêm túc',
    icon: 'favorite',
    desc: 'Tìm hiểu chân thành, rõ ràng',
  },
  {
    code: 'LONG_TERM',
    labelVi: 'Gắn bó lâu dài',
    icon: 'handshake',
    desc: 'Hướng tới cam kết bền vững',
  },
  {
    code: 'CASUAL',
    labelVi: 'Tìm hiểu nhẹ nhàng',
    icon: 'spa',
    desc: 'Không áp lực, để cảm xúc tự nhiên',
  },
  {
    code: 'FRIENDSHIP',
    labelVi: 'Kết bạn đồng điệu',
    icon: 'diversity_1',
    desc: 'Mở rộng kết nối cùng sở thích',
  },
];

function getInterestIcon(code: string): string {
  const c = code.toLowerCase();
  if (c.includes('coffee') || c.includes('cafe')) return 'local_cafe';
  if (c.includes('music') || c.includes('indie') || c.includes('acoustic')) return 'music_note';
  if (c.includes('book') || c.includes('read')) return 'menu_book';
  if (c.includes('travel') || c.includes('trek') || c.includes('camp')) return 'backpack';
  if (c.includes('photo') || c.includes('film') || c.includes('movie')) return 'photo_camera';
  if (c.includes('cook') || c.includes('food') || c.includes('vegan')) return 'skillet';
  if (c.includes('pet') || c.includes('cat') || c.includes('dog')) return 'pets';
  if (c.includes('sport') || c.includes('run') || c.includes('gym') || c.includes('yoga'))
    return 'Directions_run'.toLowerCase();
  if (c.includes('art') || c.includes('design')) return 'palette';
  if (c.includes('game') || c.includes('tech') || c.includes('code')) return 'terminal';
  return 'auto_awesome';
}

function formatGenderVi(g: Gender): string {
  if (g === 'FEMALE') return 'Nữ';
  if (g === 'MALE') return 'Nam';
  if (g === 'OTHER') return 'Khác';
  return 'Tất cả mọi người';
}

export const ProfilePage: React.FC = () => {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const currentUser = useAuthStore((s) => s.user);
  const updateLocalProfile = useAuthStore((s) => s.updateLocalProfile);
  const clearSession = useAuthStore((s) => s.clearSession);
  const agentConnected = useP2PStore((s) => s.agentConnected);
  const stompConnected = useP2PStore((s) => s.stompConnected);
  const resetP2PState = useP2PStore((s) => s.resetP2PState);

  const [activeTab, setActiveTab] = useState<ProfileTab>('showcase');
  const [banner, setBanner] = useState<{ text: string; isError: boolean } | null>(null);
  const [deleteConfirmText, setDeleteConfirmText] = useState('');
  const [deleteModalOpen, setDeleteModalOpen] = useState(false);

  // Form states
  const [displayName, setDisplayName] = useState('');
  const [age, setAge] = useState<number>(22);
  const [ageInput, setAgeInput] = useState<string>('22');
  const [gender, setGender] = useState<Gender>('MALE');
  const [bio, setBio] = useState('');
  const [avatarUrl, setAvatarUrl] = useState('');
  const [photoUrls, setPhotoUrls] = useState<string[]>([]);
  const [newPhotoUrl, setNewPhotoUrl] = useState('');
  const [lightboxPhoto, setLightboxPhoto] = useState<string | null>(null);
  const [avatarFilter, setAvatarFilter] = useState<'all' | AvatarCategory>('all');
  const [selectedCodes, setSelectedCodes] = useState<string[]>([]);
  const [customInterestInput, setCustomInterestInput] = useState('');

  // Tùy chọn tìm kiếm hai chiều (Preferences)
  const [preferredGender, setPreferredGender] = useState<Gender>('ALL');
  const [minAge, setMinAge] = useState<number>(18);
  const [minAgeInput, setMinAgeInput] = useState<string>('18');
  const [maxAge, setMaxAge] = useState<number>(30);
  const [maxAgeInput, setMaxAgeInput] = useState<string>('30');
  const [relationshipGoal, setRelationshipGoal] = useState<RelationshipGoal>('SERIOUS_DATING');

  // Bảng hỏi tương thích (Questionnaire Answers)
  const [answersByCode, setAnswersByCode] = useState<
    Record<string, { answerValue: number; importanceWeight: number }>
  >({});

  const editFormTopRef = useRef<HTMLDivElement | null>(null);
  const preferencesSectionRef = useRef<HTMLDivElement | null>(null);

  const catalogQuery = useQuery({
    queryKey: ['profile-catalog'],
    queryFn: getProfileCatalogApi,
  });

  const extendedProfileQuery = useQuery({
    queryKey: ['my-extended-profile'],
    queryFn: getMyExtendedProfileApi,
  });

  const matchesQuery = useQuery({
    queryKey: ['my-matches'],
    queryFn: getMyMatchesApi,
  });

  const blockedUsersQuery = useQuery({
    queryKey: ['blocked-users'],
    queryFn: getMyBlockedUsersApi,
  });

  useEffect(() => {
    if (extendedProfileQuery.data) {
      const p = extendedProfileQuery.data;
      setDisplayName(p.displayName);
      setAge(p.age);
      setAgeInput(String(p.age));
      setGender(p.gender === 'ALL' ? 'OTHER' : p.gender);
      setBio(p.bio || '');
      const primary = (p.avatarUrl || '').trim();
      setAvatarUrl(primary);
      setPhotoUrls(
        (p.photoUrls || [])
          .map((u) => u.trim())
          .filter((u) => u.length > 0 && u !== primary)
          .slice(0, 5)
      );
      setSelectedCodes((p.interestCodes || []).map((c) => c.toLowerCase()));

      if (p.preferences) {
        setPreferredGender(p.preferences.preferredGender || 'ALL');
        const lo = p.preferences.minAge ?? 18;
        const hi = p.preferences.maxAge ?? 35;
        setMinAge(lo);
        setMinAgeInput(String(lo));
        setMaxAge(hi);
        setMaxAgeInput(String(hi));
        setRelationshipGoal(p.preferences.relationshipGoal || 'SERIOUS_DATING');
      }

      const map: Record<string, { answerValue: number; importanceWeight: number }> = {};
      for (const ans of p.questionnaireAnswers || []) {
        map[ans.questionCode] = {
          answerValue: ans.answerValue,
          importanceWeight: ans.importanceWeight,
        };
      }
      setAnswersByCode(map);
    }
  }, [extendedProfileQuery.data]);

  const updateMutation = useMutation({
    mutationFn: updateMyExtendedProfileApi,
    onSuccess: (updated) => {
      queryClient.setQueryData(['my-extended-profile'], updated);
      queryClient.invalidateQueries({ queryKey: ['my-profile'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });

      if (currentUser?.profile) {
        updateLocalProfile({
          ...currentUser.profile,
          displayName: updated.displayName,
          age: updated.age,
          gender: updated.gender,
          interestedIn: updated.preferences.preferredGender,
          bio: updated.bio,
          avatarUrl: updated.avatarUrl,
          photoUrls: updated.photoUrls,
          interests: updated.interestCodes,
        });
      }

      setBanner({
        text: `Đã lưu hồ sơ, tùy chọn tìm kiếm & bảng hỏi thành công (Độ hoàn thiện: ${updated.profileCompletionPercent}%)!`,
        isError: false,
      });
      window.scrollTo({ top: 0, behavior: 'smooth' });
    },
    onError: (err) => {
      setBanner({
        text: extractApiErrorMessage(err, 'Không thể lưu hồ sơ mở rộng'),
        isError: true,
      });
    },
  });

  const unblockMutation = useMutation({
    mutationFn: unblockUserApi,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['blocked-users'] });
      queryClient.invalidateQueries({ queryKey: ['discovery-suggestions'] });
      queryClient.invalidateQueries({ queryKey: ['daily-recommendations'] });
    },
    onError: (err) => {
      setBanner({
        text: extractApiErrorMessage(err, 'Không thể bỏ chặn người dùng'),
        isError: true,
      });
    },
  });

  const deleteAccountMutation = useMutation({
    mutationFn: deleteMyAccountApi,
    onSuccess: () => {
      clearSession();
      resetP2PState();
      queryClient.clear();
      navigate('/login', { replace: true });
    },
    onError: (err) => {
      setBanner({
        text: extractApiErrorMessage(err, 'Không thể xóa tài khoản lúc này'),
        isError: true,
      });
    },
  });

  const jumpToEdit = (focusSection?: 'preferences') => {
    setActiveTab('edit');
    window.setTimeout(() => {
      if (focusSection === 'preferences' && preferencesSectionRef.current) {
        preferencesSectionRef.current.scrollIntoView({ behavior: 'smooth', block: 'start' });
      } else {
        editFormTopRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      }
    }, 60);
  };

  const toggleInterestCode = (code: string) => {
    const norm = code.trim().toLowerCase();
    if (!norm) return;
    setSelectedCodes((prev) =>
      prev.includes(norm) ? prev.filter((c) => c !== norm) : [...prev, norm]
    );
  };

  const handleAddCustomInterest = () => {
    const clean = customInterestInput.trim().toLowerCase();
    if (!clean) return;
    if (!selectedCodes.includes(clean)) {
      setSelectedCodes((prev) => [...prev, clean]);
    }
    setCustomInterestInput('');
  };

  const setQuestionAnswerValue = (qCode: string, val: number) => {
    setAnswersByCode((prev) => ({
      ...prev,
      [qCode]: {
        answerValue: val,
        importanceWeight: prev[qCode]?.importanceWeight ?? 2,
      },
    }));
  };

  const setQuestionImportance = (qCode: string, weight: number) => {
    setAnswersByCode((prev) => ({
      ...prev,
      [qCode]: {
        answerValue: prev[qCode]?.answerValue ?? 3,
        importanceWeight: weight,
      },
    }));
  };

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    setBanner(null);

    const parsedAge = Number(ageInput);
    const parsedMinAge = Number(minAgeInput);
    const parsedMaxAge = Number(maxAgeInput);

    if (!displayName.trim()) {
      setBanner({ text: 'Vui lòng nhập tên hiển thị của bạn', isError: true });
      return;
    }
    if (!Number.isInteger(parsedAge) || parsedAge < 18 || parsedAge > 99) {
      setBanner({ text: 'Độ tuổi phải là số nguyên từ 18 đến 99', isError: true });
      return;
    }
    if (
      !Number.isInteger(parsedMinAge) ||
      !Number.isInteger(parsedMaxAge) ||
      parsedMinAge < 18 ||
      parsedMaxAge > 99 ||
      parsedMinAge > parsedMaxAge
    ) {
      setBanner({
        text: 'Khoảng tuổi tìm kiếm không hợp lệ (18–99 và Tuổi tối thiểu ≤ Tuổi tối đa)',
        isError: true,
      });
      return;
    }
    setAge(parsedAge);
    setMinAge(parsedMinAge);
    setMaxAge(parsedMaxAge);

    const questionnaireAnswers: QuestionAnswerDto[] = Object.entries(answersByCode).map(
      ([questionCode, item]) => ({
        questionCode,
        answerValue: item.answerValue,
        importanceWeight: item.importanceWeight,
      })
    );

    const cleanPrimary = avatarUrl.trim().slice(0, 300);
    const cleanGallery = Array.from(
      new Set(
        photoUrls
          .map((u) => u.trim().slice(0, 300))
          .filter((u) => u.length > 0 && u !== cleanPrimary)
      )
    ).slice(0, 5);

    const payload: UpdateExtendedProfileRequest = {
      displayName: displayName.trim().slice(0, 80),
      age: parsedAge,
      gender,
      bio: bio.trim().slice(0, 500),
      avatarUrl: cleanPrimary,
      interestCodes: selectedCodes,
      preferences: {
        preferredGender,
        minAge: parsedMinAge,
        maxAge: parsedMaxAge,
        relationshipGoal,
      },
      questionnaireAnswers,
      photoUrls: cleanGallery,
    };

    updateMutation.mutate(payload);
  };

  const catalogInterests = catalogQuery.data?.interests || [];
  const catalogGoals = catalogQuery.data?.relationshipGoals || [];
  const catalogQuestions = catalogQuery.data?.questions || [];
  const extProfile = extendedProfileQuery.data;
  const blockedUsers = blockedUsersQuery.data || [];

  const completionPct = extProfile?.profileCompletionPercent ?? 60;
  const responseRatePct = Math.round((extProfile?.responseRate ?? 1) * 100);
  const matchesCount = (matchesQuery.data || []).length;
  const answeredCount = Object.keys(answersByCode).length;
  const totalQuestions = catalogQuestions.length || 5;

  const interestNameByCode = useMemo(() => {
    const map: Record<string, string> = {};
    for (const item of catalogInterests) {
      map[item.code.toLowerCase()] = item.nameVi;
    }
    return map;
  }, [catalogInterests]);

  const customSelectedCodes = useMemo(() => {
    const catalogSet = new Set(catalogInterests.map((i) => i.code.toLowerCase()));
    return selectedCodes.filter((c) => !catalogSet.has(c));
  }, [selectedCodes, catalogInterests]);

  const currentGoalLabel =
    catalogGoals.find((g) => g.code === relationshipGoal)?.labelVi ||
    DEFAULT_GOALS.find((g) => g.code === relationshipGoal)?.labelVi ||
    'Hẹn hò nghiêm túc';

  if (extendedProfileQuery.isLoading || catalogQuery.isLoading) {
    return (
      <div className="max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-12">
        <div className="bg-surface-container-lowest rounded-3xl p-10 shadow-editorial-card border border-outline-variant/30 animate-pulse space-y-4">
          <div className="h-8 w-64 bg-surface-container-high rounded-full" />
          <div className="h-4 w-full bg-surface-container rounded-full" />
          <div className="h-48 w-full bg-surface-container-low rounded-3xl" />
        </div>
      </div>
    );
  }

  if (extendedProfileQuery.isError || catalogQuery.isError) {
    return (
      <div className="max-w-3xl mx-auto px-4 sm:px-6 lg:px-8 py-12">
        <div className="bg-surface-container-lowest rounded-3xl p-8 shadow-editorial-card border border-error/30 text-center space-y-4">
          <span className="material-symbols-outlined text-[42px] text-error">cloud_off</span>
          <h2 className="font-headline-sm text-headline-sm text-on-surface">
            Không thể tải dữ liệu hồ sơ mở rộng
          </h2>
          <p className="font-body-md text-body-md text-on-surface-variant">
            {extractApiErrorMessage(extendedProfileQuery.error || catalogQuery.error)}
          </p>
          <button
            type="button"
            onClick={() => {
              extendedProfileQuery.refetch();
              catalogQuery.refetch();
            }}
            className="px-6 py-2.5 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md"
          >
            Thử tải lại
          </button>
        </div>
      </div>
    );
  }

  const circleCircumference = 339.29;
  const circleOffset = circleCircumference * (1 - Math.max(0, Math.min(100, completionPct)) / 100);

  return (
    <div className="relative w-full max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 pb-12">
      {/* Ambient Decorative Glows (Stitch 04_DESKTOP & 11_MOBILE) */}
      <div className="absolute -top-10 left-1/3 w-80 h-80 bg-primary-fixed/25 dark:bg-primary-container/15 rounded-full blur-3xl pointer-events-none -z-10" />
      <div className="absolute top-64 right-6 w-72 h-72 bg-secondary-fixed/30 dark:bg-secondary-container/10 rounded-full blur-3xl pointer-events-none -z-10" />

      {/* =====================================================================
          TOP BREADCRUMB, COMPLETENESS CAPSULE & VIEW SWITCHER
          ===================================================================== */}
      <div className="flex flex-wrap items-center justify-between gap-3 pt-2 md:pt-4 mb-6">
        <div className="flex items-center gap-1.5 font-label-md text-label-md text-on-surface-variant">
          <button
            type="button"
            onClick={() => navigate('/today')}
            className="hover:text-on-surface transition-colors"
          >
            Trang Chủ
          </button>
          <span className="material-symbols-outlined text-[16px] text-outline">chevron_right</span>
          <span className="text-primary-container dark:text-primary font-bold">Hồ Sơ Của Tôi</span>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          {/* Completeness Capsule */}
          <div className="hidden sm:flex items-center gap-3 bg-surface-container-lowest px-4 py-1.5 rounded-full shadow-sm border border-outline-variant/35">
            <div className="flex items-center gap-1.5 text-on-surface font-label-md text-label-md">
              <span className="material-symbols-outlined text-secondary text-[18px] icon-filled">
                verified
              </span>
              <span>
                Hoàn thiện:{' '}
                <strong className="text-primary-container dark:text-primary">
                  {completionPct}%
                </strong>
              </span>
            </div>
            <div className="w-20 h-2 bg-surface-container-high rounded-full overflow-hidden">
              <div
                className="h-full bg-primary-container rounded-full transition-all duration-500"
                style={{ width: `${completionPct}%` }}
              />
            </div>
            {completionPct < 100 && activeTab === 'showcase' && (
              <button
                type="button"
                onClick={() => jumpToEdit()}
                className="text-primary-container dark:text-secondary font-label-sm text-label-sm hover:underline"
              >
                Bổ sung
              </button>
            )}
          </div>

          {/* Segmented View Switcher */}
          <div className="flex items-center bg-surface-container-low p-1 rounded-full border border-outline-variant/30">
            <button
              type="button"
              onClick={() => setActiveTab('showcase')}
              className={`px-3.5 py-1.5 rounded-full font-label-md text-label-md flex items-center gap-1.5 transition-all ${
                activeTab === 'showcase'
                  ? 'bg-primary-container text-on-primary-container shadow-sm'
                  : 'text-on-surface-variant hover:text-on-surface'
              }`}
            >
              <span className="material-symbols-outlined text-[16px]">visibility</span>
              <span>Tổng Quan</span>
            </button>
            <button
              type="button"
              onClick={() => setActiveTab('edit')}
              className={`px-3.5 py-1.5 rounded-full font-label-md text-label-md flex items-center gap-1.5 transition-all ${
                activeTab === 'edit'
                  ? 'bg-primary-container text-on-primary-container shadow-sm'
                  : 'text-on-surface-variant hover:text-on-surface'
              }`}
            >
              <span className="material-symbols-outlined text-[16px]">edit_note</span>
              <span>Chỉnh Sửa & S(A,B)</span>
            </button>
          </div>
        </div>
      </div>

      {/* Status Banner */}
      {banner && (
        <div
          className={`mb-6 p-4 rounded-2xl border flex items-center justify-between gap-3 animate-fade-up ${
            banner.isError
              ? 'bg-error-container/70 text-on-error-container border-error/40'
              : 'bg-emerald-500/15 text-emerald-800 dark:text-emerald-200 border-emerald-500/30'
          }`}
        >
          <div className="flex items-center gap-2.5 font-label-md text-label-md">
            <span className="material-symbols-outlined text-[20px]">
              {banner.isError ? 'error' : 'check_circle'}
            </span>
            <span>{banner.text}</span>
          </div>
          <button
            type="button"
            onClick={() => setBanner(null)}
            className="w-8 h-8 rounded-full hover:bg-black/10 flex items-center justify-center shrink-0"
          >
            <span className="material-symbols-outlined text-[18px]">close</span>
          </button>
        </div>
      )}

      {/* =====================================================================
          12-COLUMN ASYMMETRIC BENTO GRID (Stitch 04_DESKTOP & 11_MOBILE)
          ===================================================================== */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
        {/* ===================================================================
            LEFT COLUMN (4 COLS): IDENTITY CARD + METRICS + SAFETY/BLOCKS
            =================================================================== */}
        <div className="lg:col-span-4 flex flex-col gap-6 lg:sticky lg:top-24">
          {/* 1. Main User Identity Card with SVG Completion Ring */}
          <div className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 shadow-editorial-card border border-outline-variant/30 relative overflow-hidden flex flex-col items-center text-center">
            <div className="absolute -top-16 inset-x-0 h-36 bg-gradient-to-b from-primary-fixed-dim/35 dark:from-primary-container/25 via-transparent to-transparent pointer-events-none" />

            {/* SVG Progress Ring + Avatar */}
            <div className="relative mt-1 mb-4">
              <svg className="w-36 h-36 -rotate-90 transform" viewBox="0 0 120 120">
                <circle
                  className="text-surface-container-high"
                  cx="60"
                  cy="60"
                  fill="none"
                  r="54"
                  stroke="currentColor"
                  strokeWidth="4.5"
                />
                <circle
                  className="text-primary-container dark:text-secondary transition-all duration-700"
                  cx="60"
                  cy="60"
                  fill="none"
                  r="54"
                  stroke="currentColor"
                  strokeDasharray={circleCircumference}
                  strokeDashoffset={circleOffset}
                  strokeLinecap="round"
                  strokeWidth="4.5"
                />
              </svg>

              <div className="absolute inset-2.5 rounded-full overflow-hidden p-1 bg-surface-container-lowest flex items-center justify-center shadow-sm">
                <AvatarFrame
                  avatarUrl={avatarUrl}
                  displayName={displayName || currentUser?.username || 'Tôi'}
                  size={108}
                />
              </div>

              <div
                className="absolute bottom-1 right-2 w-8 h-8 rounded-full bg-primary-container text-on-primary-container flex items-center justify-center shadow-md"
                title={`Độ hoàn thiện hồ sơ: ${completionPct}%`}
              >
                <span className="material-symbols-outlined text-[18px] icon-filled">verified</span>
              </div>
            </div>

            <div className="flex items-baseline justify-center gap-1.5 mb-1">
              <h1 className="font-serif text-2xl font-semibold text-on-surface">
                {displayName || currentUser?.username || 'Người dùng'}
              </h1>
              <span className="font-headline-sm text-headline-sm text-on-surface-variant font-normal">
                , {age}
              </span>
            </div>

            <p className="font-label-md text-label-md text-primary-container dark:text-secondary mb-2">
              🎯 {currentGoalLabel}
            </p>

            <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-surface-container-low dark:bg-surface-container-high text-on-surface-variant font-label-sm text-label-sm mb-5 border border-outline-variant/30">
              <span
                className={`w-2 h-2 rounded-full ${
                  agentConnected ? 'bg-emerald-500 animate-pulse' : 'bg-amber-500'
                }`}
              />
              <span>
                @{currentUser?.username} • {agentConnected ? 'P2P Trực tuyến' : 'Chế độ Web'}
              </span>
            </div>

            <div className="w-full grid grid-cols-2 lg:grid-cols-1 gap-2.5">
              <button
                type="button"
                onClick={() => (activeTab === 'edit' ? setActiveTab('showcase') : jumpToEdit())}
                className="w-full min-h-[44px] py-2.5 px-4 rounded-full bg-primary-container hover:bg-primary text-on-primary-container font-label-md text-label-md shadow-sm transition-all flex items-center justify-center gap-2"
              >
                <span className="material-symbols-outlined text-[18px]">
                  {activeTab === 'edit' ? 'visibility' : 'edit_note'}
                </span>
                <span>{activeTab === 'edit' ? 'Xem trước hồ sơ' : 'Chỉnh sửa hồ sơ'}</span>
              </button>

              <button
                type="button"
                onClick={() => navigate('/today')}
                className="w-full min-h-[44px] py-2.5 px-4 rounded-full bg-surface-container-low dark:bg-surface-container-highest hover:bg-surface-container-high text-on-surface font-label-md text-label-md transition-all flex items-center justify-center gap-2 border border-outline-variant/30"
              >
                <span className="material-symbols-outlined text-[18px]">auto_awesome</span>
                <span>5 Gợi ý hôm nay</span>
              </button>
            </div>
          </div>

          {/* 2. Activity & Connection Metrics Bento Card */}
          <div className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 shadow-editorial-card border border-outline-variant/30">
            <div className="flex items-center justify-between mb-4">
              <span className="font-headline-sm text-headline-sm text-on-surface">
                Chỉ Số Kết Nối Thực
              </span>
              <span className="font-label-sm text-[10.5px] text-secondary bg-secondary-container/15 px-2.5 py-0.5 rounded-full">
                Thuật toán S(A,B)
              </span>
            </div>

            <div className="grid grid-cols-3 gap-2.5 text-center mb-4">
              <div className="bg-surface-container-low dark:bg-surface-container p-3 rounded-2xl flex flex-col items-center">
                <span className="material-symbols-outlined text-primary-container dark:text-primary mb-1 text-[22px] icon-filled">
                  diversity_1
                </span>
                <span className="font-headline-md text-headline-sm text-on-surface font-bold">
                  {matchesCount}
                </span>
                <span className="font-label-sm text-[10.5px] text-on-surface-variant">
                  Ghép đôi
                </span>
              </div>

              <div className="bg-surface-container-low dark:bg-surface-container p-3 rounded-2xl flex flex-col items-center">
                <span className="material-symbols-outlined text-secondary mb-1 text-[22px] icon-filled">
                  bolt
                </span>
                <span className="font-headline-md text-headline-sm text-on-surface font-bold">
                  {responseRatePct}%
                </span>
                <span className="font-label-sm text-[10.5px] text-on-surface-variant">
                  Phản hồi
                </span>
              </div>

              <div className="bg-surface-container-low dark:bg-surface-container p-3 rounded-2xl flex flex-col items-center">
                <span className="material-symbols-outlined text-tertiary-container mb-1 text-[22px] icon-filled">
                  verified
                </span>
                <span className="font-headline-md text-headline-sm text-on-surface font-bold">
                  {completionPct}%
                </span>
                <span className="font-label-sm text-[10.5px] text-on-surface-variant">
                  Hoàn thiện
                </span>
              </div>
            </div>

            <div className="bg-surface-container-low dark:bg-surface-container p-3.5 rounded-2xl flex items-center gap-3 border border-outline-variant/25">
              <div className="w-10 h-10 rounded-full bg-secondary-container/20 text-secondary flex items-center justify-center shrink-0">
                <span className="material-symbols-outlined text-[20px]">psychology</span>
              </div>
              <div className="min-w-0">
                <p className="font-label-md text-label-md text-on-surface truncate">
                  Bảng hỏi lối sống: {answeredCount}/{totalQuestions} câu
                </p>
                <p className="font-body-sm text-[12px] text-on-surface-variant">
                  Tối ưu độ chính xác gợi ý hai chiều mỗi ngày
                </p>
              </div>
            </div>
          </div>

          {/* 3. Trung Tâm An Toàn & Danh Sách Đã Chặn (SafetyController Sync) */}
          <div className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-5 shadow-editorial-card border border-outline-variant/30 space-y-3">
            <div className="flex items-center justify-between">
              <div className="flex items-center gap-2.5">
                <div className="w-9 h-9 rounded-full bg-primary-fixed dark:bg-primary-container/25 text-primary-container dark:text-primary flex items-center justify-center">
                  <span className="material-symbols-outlined text-[20px]">shield_lock</span>
                </div>
                <div>
                  <p className="font-label-md text-label-md text-on-surface">
                    An Toàn & Quyền Riêng Tư
                  </p>
                  <p className="font-body-sm text-[11.5px] text-on-surface-variant">
                    STOMP {stompConnected ? 'Đã kết nối' : 'Đang chờ'} • P2P{' '}
                    {agentConnected ? 'Sẵn sàng' : 'Chờ Agent'}
                  </p>
                </div>
              </div>
              <span className="material-symbols-outlined text-emerald-500 text-[20px] icon-filled">
                check_circle
              </span>
            </div>

            {blockedUsers.length > 0 ? (
              <div className="pt-2 border-t border-outline-variant/25 space-y-2">
                <span className="font-label-sm text-[10.5px] uppercase tracking-wider text-outline block">
                  Tài khoản đang chặn ({blockedUsers.length})
                </span>
                <div className="space-y-1.5 max-h-40 overflow-y-auto no-scrollbar">
                  {blockedUsers.map((b) => (
                    <div
                      key={b.targetUserId}
                      className="flex items-center justify-between gap-2 p-2.5 rounded-xl bg-surface-container-low dark:bg-surface-container"
                    >
                      <div className="min-w-0">
                        <p className="font-label-sm text-label-sm text-on-surface truncate">
                          {b.targetDisplayName} (@{b.targetUsername})
                        </p>
                        {b.reason && (
                          <p className="font-body-sm text-[11px] text-on-surface-variant truncate">
                            Lý do: {b.reason}
                          </p>
                        )}
                      </div>
                      <button
                        type="button"
                        disabled={unblockMutation.isPending}
                        onClick={() => unblockMutation.mutate(b.targetUserId)}
                        className="px-2.5 py-1 rounded-full bg-surface-container-highest hover:bg-primary-container hover:text-on-primary-container font-label-sm text-[11px] text-on-surface shrink-0 transition-colors"
                      >
                        Bỏ chặn
                      </button>
                    </div>
                  ))}
                </div>
              </div>
            ) : (
              <p className="font-body-sm text-[12px] text-on-surface-variant pt-1 border-t border-outline-variant/20">
                Danh sách chặn trống. Bạn có thể báo cáo hoặc chặn bất kỳ tài khoản nào ngay trong khung trò chuyện.
              </p>
            )}
          </div>
        </div>

        {/* ===================================================================
            RIGHT COLUMN (8 COLS): SHOWCASE BENTO OR FULL EDIT FORM
            =================================================================== */}
        <div className="lg:col-span-8 flex flex-col gap-6" ref={editFormTopRef}>
          {activeTab === 'showcase' ? (
            <>
              {/* 1. Editorial Bio Quote Card */}
              <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-8 shadow-editorial-card border border-outline-variant/30 relative">
                <div className="flex items-center justify-between mb-4">
                  <div className="flex items-center gap-2 text-primary-container dark:text-secondary">
                    <span className="material-symbols-outlined text-[22px]">format_quote</span>
                    <span className="font-label-sm text-label-sm uppercase tracking-wider">
                      Đôi Lời Giới Thiệu Bản Thân
                    </span>
                  </div>
                  <button
                    type="button"
                    onClick={() => jumpToEdit()}
                    className="px-3 py-1 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface-variant hover:text-on-surface font-label-sm text-label-sm flex items-center gap-1 transition-colors"
                  >
                    <span className="material-symbols-outlined text-[15px]">edit</span>
                    <span>Chỉnh sửa</span>
                  </button>
                </div>

                <blockquote className="font-serif text-xl sm:text-2xl italic text-on-surface leading-relaxed mb-5">
                  “
                  {bio && bio.trim().length > 0
                    ? bio
                    : 'Hãy viết đôi dòng giới thiệu chân thực về tính cách, nhịp sống và điều bạn trân trọng để tăng điểm tương hợp hai chiều.'}
                  ”
                </blockquote>

                <div className="flex flex-wrap gap-2">
                  <span className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-surface-container font-label-md text-label-md text-on-surface">
                    <span className="material-symbols-outlined text-[16px] text-primary-container dark:text-primary">
                      person
                    </span>
                    {formatGenderVi(gender)} • {age} tuổi
                  </span>
                  <span className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-surface-container font-label-md text-label-md text-on-surface">
                    <span className="material-symbols-outlined text-[16px] text-secondary">
                      favorite
                    </span>
                    {currentGoalLabel}
                  </span>
                  <span className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-surface-container font-label-md text-label-md text-on-surface">
                    <span className="material-symbols-outlined text-[16px] text-tertiary">
                      sell
                    </span>
                    {selectedCodes.length} sở thích IDF
                  </span>
                </div>
              </section>

              {/* Bộ sưu tập hình ảnh hiển thị trên hồ sơ */}
              {(() => {
                const showcasePhotos = Array.from(
                  new Set([avatarUrl.trim(), ...photoUrls.map((u) => u.trim())].filter(Boolean))
                );
                return (
                  <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30">
                    <div className="flex items-center justify-between mb-4">
                      <div>
                        <h2 className="font-headline-sm text-headline-sm text-on-surface flex items-center gap-2">
                          <span className="material-symbols-outlined text-[20px] text-primary-container dark:text-primary">
                            photo_library
                          </span>
                          <span>Bộ Sưu Tập Hình Ảnh ({showcasePhotos.length}/6)</span>
                        </h2>
                        <p className="font-body-sm text-body-sm text-on-surface-variant">
                          Những hình ảnh người khác sẽ thấy khi xem chi tiết hồ sơ của bạn
                        </p>
                      </div>
                      <button
                        type="button"
                        onClick={() => jumpToEdit()}
                        className="text-primary-container dark:text-primary font-label-md text-label-md hover:underline flex items-center gap-1 shrink-0"
                      >
                        <span className="material-symbols-outlined text-[16px]">add_photo_alternate</span>
                        <span>Quản lý ảnh</span>
                      </button>
                    </div>

                    {showcasePhotos.length > 0 ? (
                      <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 gap-3">
                        {showcasePhotos.map((url, idx) => (
                          <button
                            key={`${url}-${idx}`}
                            type="button"
                            onClick={() => setLightboxPhoto(url)}
                            className="group relative aspect-square rounded-2xl overflow-hidden bg-surface-container-high border border-outline-variant/35 shadow-sm focus:outline-none"
                          >
                            <img
                              src={url}
                              alt={`Ảnh hồ sơ ${idx + 1}`}
                              referrerPolicy="no-referrer"
                              loading="lazy"
                              className="w-full h-full object-cover object-top group-hover:scale-105 transition-transform duration-500"
                            />
                            {idx === 0 && (
                              <span className="absolute top-2 left-2 px-2 py-0.5 rounded-full bg-black/60 backdrop-blur-sm text-white font-label-sm text-[10px]">
                                Ảnh chính
                              </span>
                            )}
                            <span className="absolute inset-0 bg-black/0 group-hover:bg-black/20 transition-colors flex items-center justify-center">
                              <span className="material-symbols-outlined text-white opacity-0 group-hover:opacity-100 transition-opacity text-[24px] drop-shadow">
                                zoom_in
                              </span>
                            </span>
                          </button>
                        ))}
                      </div>
                    ) : (
                      <p className="font-body-sm text-body-sm text-on-surface-variant italic">
                        Chưa có hình ảnh nào. Nhấn “Quản lý ảnh” để thêm hình ảnh nổi bật cho hồ sơ.
                      </p>
                    )}
                  </section>
                );
              })()}

              {/* Gợi ý hoàn thiện hồ sơ nếu chưa đạt 100% */}
              {extProfile?.missingCompletionHints &&
                extProfile.missingCompletionHints.length > 0 && (
                  <section className="bg-gradient-to-r from-secondary-container/15 via-surface-container-lowest to-primary-container/10 rounded-3xl p-5 sm:p-6 border border-secondary/30 flex flex-col sm:flex-row items-start sm:items-center justify-between gap-4">
                    <div className="space-y-1.5">
                      <div className="flex items-center gap-2 font-label-md text-label-md text-secondary">
                        <span className="material-symbols-outlined text-[20px]">tips_and_updates</span>
                        <span>Gợi ý tăng điểm hoàn thiện hồ sơ (w = 0.05 trong S(A,B))</span>
                      </div>
                      <ul className="list-disc list-inside font-body-sm text-body-sm text-on-surface-variant space-y-0.5">
                        {extProfile.missingCompletionHints.map((hint, idx) => (
                          <li key={idx}>{hint}</li>
                        ))}
                      </ul>
                    </div>
                    <button
                      type="button"
                      onClick={() => jumpToEdit()}
                      className="px-4 py-2.5 rounded-full bg-secondary-container text-on-secondary-container font-label-md text-label-md shrink-0 shadow-sm hover:opacity-95 transition-opacity"
                    >
                      Hoàn thiện ngay
                    </button>
                  </section>
                )}

              {/* 2. Thông Tin Chi Tiết & Sở Thích Chuẩn Hóa IDF */}
              <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30">
                <div className="flex items-center justify-between mb-5">
                  <div>
                    <h2 className="font-headline-sm text-headline-sm text-on-surface">
                      Thông Tin Chi Tiết & Phong Cách Sống
                    </h2>
                    <p className="font-body-sm text-body-sm text-on-surface-variant">
                      Dữ liệu chuẩn hóa dùng trực tiếp để tính độ tương đồng Jaccard-IDF (w = 0.30)
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => jumpToEdit()}
                    className="text-primary-container dark:text-primary font-label-md text-label-md hover:underline flex items-center gap-1"
                  >
                    <span className="material-symbols-outlined text-[16px]">tune</span>
                    <span>Cập nhật</span>
                  </button>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-3 gap-3.5 mb-6">
                  <div className="p-4 rounded-2xl bg-surface-container-low dark:bg-surface-container flex items-start gap-3">
                    <div className="w-9 h-9 rounded-full bg-surface-container-highest flex items-center justify-center text-primary-container dark:text-primary shrink-0">
                      <span className="material-symbols-outlined text-[19px]">badge</span>
                    </div>
                    <div>
                      <span className="font-label-sm text-[11px] text-on-surface-variant block">
                        Giới tính & Độ tuổi
                      </span>
                      <span className="font-label-lg text-label-lg text-on-surface">
                        {formatGenderVi(gender)}, {age} tuổi
                      </span>
                    </div>
                  </div>

                  <div className="p-4 rounded-2xl bg-surface-container-low dark:bg-surface-container flex items-start gap-3">
                    <div className="w-9 h-9 rounded-full bg-surface-container-highest flex items-center justify-center text-secondary shrink-0">
                      <span className="material-symbols-outlined text-[19px]">quiz</span>
                    </div>
                    <div>
                      <span className="font-label-sm text-[11px] text-on-surface-variant block">
                        Bảng hỏi đồng điệu
                      </span>
                      <span className="font-label-lg text-label-lg text-on-surface">
                        {answeredCount}/{totalQuestions} tiêu chí
                      </span>
                    </div>
                  </div>

                  <div className="p-4 rounded-2xl bg-surface-container-low dark:bg-surface-container flex items-start gap-3 sm:col-span-2 md:col-span-1">
                    <div className="w-9 h-9 rounded-full bg-surface-container-highest flex items-center justify-center text-tertiary shrink-0">
                      <span className="material-symbols-outlined text-[19px]">mail</span>
                    </div>
                    <div className="min-w-0">
                      <span className="font-label-sm text-[11px] text-on-surface-variant block">
                        Email đăng ký
                      </span>
                      <span className="font-label-md text-label-md text-on-surface truncate block">
                        {currentUser?.email || `${currentUser?.username}@matching.local`}
                      </span>
                    </div>
                  </div>
                </div>

                <div>
                  <span className="font-label-sm text-label-sm uppercase tracking-wider text-outline block mb-3">
                    Sở Thích & Lối Sống Đã Chọn ({selectedCodes.length})
                  </span>
                  {selectedCodes.length > 0 ? (
                    <div className="flex flex-wrap gap-2">
                      {selectedCodes.map((code) => (
                        <span
                          key={code}
                          className="px-3.5 py-1.5 rounded-full bg-surface-container dark:bg-surface-container-high text-on-surface font-label-md text-label-md flex items-center gap-1.5 border border-outline-variant/30 shadow-sm"
                        >
                          <span className="material-symbols-outlined text-[16px] text-primary-container dark:text-secondary">
                            {getInterestIcon(code)}
                          </span>
                          <span>{interestNameByCode[code] || code}</span>
                        </span>
                      ))}
                    </div>
                  ) : (
                    <p className="font-body-sm text-body-sm text-on-surface-variant">
                      Chưa chọn sở thích nào. Hãy chọn tối thiểu 3 sở thích để mở khóa gợi ý chính xác hơn.
                    </p>
                  )}
                </div>
              </section>

              {/* 3. Tóm tắt Câu Trả Lời Bảng Hỏi Lối Sống (w = 0.20) */}
              {catalogQuestions.length > 0 && (
                <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30">
                  <div className="flex items-center justify-between mb-4">
                    <div>
                      <h2 className="font-headline-sm text-headline-sm text-on-surface">
                        Góc Nhìn & Nhịp Sống Của Tôi
                      </h2>
                      <p className="font-body-sm text-body-sm text-on-surface-variant">
                        Trọng số tương thích lối sống hai chiều (w = 0.20)
                      </p>
                    </div>
                    <button
                      type="button"
                      onClick={() => jumpToEdit()}
                      className="px-3.5 py-1.5 rounded-full bg-surface-container-low hover:bg-surface-container-high font-label-sm text-label-sm text-on-surface transition-colors"
                    >
                      Đổi câu trả lời
                    </button>
                  </div>

                  <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
                    {catalogQuestions.map((q, idx) => {
                      const ans = answersByCode[q.code];
                      const chosenOpt = q.options.find((o) => o.value === ans?.answerValue);
                      return (
                        <div
                          key={q.code}
                          className="p-4 rounded-2xl bg-surface-container-low dark:bg-surface-container border border-outline-variant/25 flex flex-col justify-between gap-2"
                        >
                          <div className="flex items-center justify-between gap-2">
                            <span className="font-label-sm text-[11px] text-primary-container dark:text-primary">
                              Câu {idx + 1} • {q.titleVi}
                            </span>
                            {ans && (
                              <span className="px-2 py-0.5 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-[10px]">
                                Ưu tiên {ans.importanceWeight}x
                              </span>
                            )}
                          </div>
                          <p className="font-label-md text-label-md text-on-surface">
                            {chosenOpt ? chosenOpt.labelVi : 'Chưa trả lời câu hỏi này'}
                          </p>
                        </div>
                      );
                    })}
                  </div>
                </section>
              )}

              {/* 4. Tiêu Chí Tìm Kiếm Đối Phương (Stitch 04_DESKTOP & 11_MOBILE) */}
              <section className="bg-surface-container-low dark:bg-surface-container rounded-3xl p-6 sm:p-8 relative overflow-hidden border border-outline-variant/30">
                <div className="absolute -right-6 -bottom-8 opacity-5 text-on-surface pointer-events-none">
                  <span className="material-symbols-outlined text-[150px]">favorite</span>
                </div>

                <div className="flex flex-wrap items-center justify-between gap-3 mb-3 relative z-10">
                  <div>
                    <span className="font-label-sm text-label-sm uppercase tracking-wider text-primary-container dark:text-secondary">
                      Thuật Toán Cung Điểm S(A,B)
                    </span>
                    <h2 className="font-serif text-2xl font-semibold text-on-surface mt-0.5">
                      Tiêu Chí Tìm Kiếm Đối Phương
                    </h2>
                  </div>
                  <button
                    type="button"
                    onClick={() => jumpToEdit('preferences')}
                    className="px-4 py-2 rounded-full bg-surface-container-lowest text-on-surface font-label-md text-label-md shadow-sm hover:bg-surface-container-high transition-colors border border-outline-variant/35"
                  >
                    Chỉnh sửa bộ lọc
                  </button>
                </div>

                <p className="font-body-md text-body-md text-on-surface-variant mb-6 max-w-2xl relative z-10">
                  Hệ thống áp dụng bộ lọc cứng hai chiều và xếp hạng 5 hồ sơ tương hợp nhất mỗi ngày dựa trên các thông số bạn định hình bên dưới.
                </p>

                <div className="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-4 gap-3.5 relative z-10">
                  <div className="bg-surface-container-lowest p-4 rounded-2xl shadow-sm border border-outline-variant/25">
                    <div className="flex items-center gap-1.5 text-outline mb-1 font-label-sm text-label-sm">
                      <span className="material-symbols-outlined text-[16px]">cake</span>
                      <span>Độ tuổi</span>
                    </div>
                    <span className="font-headline-sm text-headline-sm text-on-surface block">
                      {minAge} – {maxAge}
                    </span>
                    <span className="font-body-sm text-[11.5px] text-on-surface-variant block mt-1">
                      Lọc cứng hai chiều
                    </span>
                  </div>

                  <div className="bg-surface-container-lowest p-4 rounded-2xl shadow-sm border border-outline-variant/25">
                    <div className="flex items-center gap-1.5 text-outline mb-1 font-label-sm text-label-sm">
                      <span className="material-symbols-outlined text-[16px]">wc</span>
                      <span>Kết nối với</span>
                    </div>
                    <span className="font-headline-sm text-headline-sm text-on-surface block">
                      {formatGenderVi(preferredGender)}
                    </span>
                    <span className="font-body-sm text-[11.5px] text-on-surface-variant block mt-1">
                      Ưu tiên hiển thị
                    </span>
                  </div>

                  <div className="bg-surface-container-lowest p-4 rounded-2xl shadow-sm border border-outline-variant/25">
                    <div className="flex items-center gap-1.5 text-outline mb-1 font-label-sm text-label-sm">
                      <span className="material-symbols-outlined text-[16px]">handshake</span>
                      <span>Mục tiêu</span>
                    </div>
                    <span className="font-label-lg text-label-lg text-primary-container dark:text-secondary font-bold block truncate">
                      {currentGoalLabel}
                    </span>
                    <span className="font-body-sm text-[11.5px] text-on-surface-variant block mt-1">
                      Trọng số w = 0.15
                    </span>
                  </div>

                  <div className="bg-surface-container-lowest p-4 rounded-2xl shadow-sm border border-outline-variant/25">
                    <div className="flex items-center gap-1.5 text-outline mb-1 font-label-sm text-label-sm">
                      <span className="material-symbols-outlined text-[16px]">hub</span>
                      <span>Kênh kết nối</span>
                    </div>
                    <span className="font-headline-sm text-headline-sm text-on-surface block">
                      Hybrid P2P
                    </span>
                    <span className="font-body-sm text-[11.5px] text-on-surface-variant block mt-1">
                      TCP Chat & UDP Live
                    </span>
                  </div>
                </div>
              </section>
            </>
          ) : (
            /* =================================================================
               EDIT TAB: FULL SYNCHRONIZED EXTENDED PROFILE & S(A,B) FORM
               ================================================================= */
            <form
              onSubmit={handleSubmit}
              noValidate
              className="space-y-6 animate-fade-up"
            >
              {/* PHẦN 1: THÔNG TIN CƠ BẢN */}
              <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30 space-y-4">
                <div className="flex items-center justify-between border-b border-outline-variant/25 pb-3">
                  <div className="flex items-center gap-2.5">
                    <span className="w-8 h-8 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md flex items-center justify-center">
                      1
                    </span>
                    <h2 className="font-headline-sm text-headline-sm text-on-surface">
                      Thông Tin Cơ Bản & Ảnh Đại Diện
                    </h2>
                  </div>
                  <span className="font-label-sm text-label-sm text-outline">Bắt buộc *</span>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
                  <div className="sm:col-span-2">
                    <label
                      htmlFor="prof-displayName"
                      className="block font-label-md text-label-md text-on-surface mb-1.5"
                    >
                      Tên hiển thị *
                    </label>
                    <input
                      id="prof-displayName"
                      type="text"
                      required
                      maxLength={80}
                      value={displayName}
                      onChange={(e) => setDisplayName(e.target.value)}
                      className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                    />
                  </div>

                  <div>
                    <label
                      htmlFor="prof-age"
                      className="block font-label-md text-label-md text-on-surface mb-1.5"
                    >
                      Tuổi (18–99) *
                    </label>
                    <input
                      id="prof-age"
                      type="number"
                      min={18}
                      max={99}
                      value={ageInput}
                      onChange={(e) => {
                        setAgeInput(e.target.value);
                        const parsed = Number(e.target.value);
                        if (!Number.isNaN(parsed) && parsed >= 18 && parsed <= 99) {
                          setAge(parsed);
                        }
                      }}
                      className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                    />
                  </div>
                </div>

                <div>
                  <span className="block font-label-md text-label-md text-on-surface mb-1.5">
                    Giới tính của bạn *
                  </span>
                  <div className="grid grid-cols-3 gap-2.5">
                    {(
                      [
                        { val: 'MALE', label: 'Nam', icon: 'male' },
                        { val: 'FEMALE', label: 'Nữ', icon: 'female' },
                        { val: 'OTHER', label: 'Khác', icon: 'transgender' },
                      ] as { val: Gender; label: string; icon: string }[]
                    ).map((gOpt) => (
                      <button
                        key={gOpt.val}
                        type="button"
                        onClick={() => setGender(gOpt.val)}
                        className={`min-h-[44px] py-2.5 px-3 rounded-2xl font-label-md text-label-md flex items-center justify-center gap-1.5 border transition-all ${
                          gender === gOpt.val
                            ? 'bg-primary-container text-on-primary-container border-primary-container shadow-sm'
                            : 'bg-surface-container-low dark:bg-surface-container text-on-surface-variant border-outline-variant/40 hover:text-on-surface'
                        }`}
                      >
                        <span className="material-symbols-outlined text-[18px]">{gOpt.icon}</span>
                        <span>{gOpt.label}</span>
                      </button>
                    ))}
                  </div>
                </div>

                <div>
                  <div className="flex items-center justify-between mb-1.5">
                    <label
                      htmlFor="prof-bio"
                      className="font-label-md text-label-md text-on-surface"
                    >
                      Lời giới thiệu bản thân
                    </label>
                    <span
                      className={`font-label-sm text-[11px] ${
                        bio.trim().length >= 20
                          ? 'text-emerald-600 dark:text-emerald-400'
                          : 'text-outline'
                      }`}
                    >
                      {bio.trim().length} ký tự (khuyến nghị ≥ 20)
                    </span>
                  </div>
                  <textarea
                    id="prof-bio"
                    rows={3}
                    maxLength={500}
                    value={bio}
                    onChange={(e) => setBio(e.target.value)}
                    placeholder="Chia sẻ đôi nét về tính cách, sở thích hoặc điều bạn trân trọng..."
                    className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                  />
                </div>

                <div>
                  <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
                    <label
                      htmlFor="prof-avatarUrl"
                      className="font-label-md text-label-md text-on-surface"
                    >
                      Ảnh đại diện (Đời thực / Khung cảnh / Anime)
                    </label>
                    <button
                      type="button"
                      onClick={() =>
                        setAvatarUrl(pickRandomAvatarPreset(avatarUrl, avatarFilter).url)
                      }
                      className="inline-flex items-center gap-1.5 px-3 py-1 rounded-full bg-primary-container/12 dark:bg-primary/15 text-primary-container dark:text-primary font-label-sm text-[11px] font-semibold hover:bg-primary-container/20 transition-colors"
                    >
                      <span className="material-symbols-outlined text-[15px]">shuffle</span>
                      <span>Chọn ngẫu nhiên</span>
                    </button>
                  </div>

                  {/* Bộ lọc nhóm ảnh mẫu */}
                  <div className="flex flex-wrap gap-1.5 mb-2.5">
                    {AVATAR_CATEGORY_TABS.map((tab) => {
                      const active = avatarFilter === tab.key;
                      return (
                        <button
                          key={tab.key}
                          type="button"
                          onClick={() => setAvatarFilter(tab.key)}
                          className={`px-3 py-1 rounded-full font-label-sm text-[11px] transition-all border ${
                            active
                              ? 'bg-primary-container text-on-primary-container border-primary-container shadow-sm'
                              : 'bg-surface-container-low dark:bg-surface-container text-on-surface-variant border-outline-variant/40 hover:border-primary-container/50'
                          }`}
                        >
                          {tab.label}
                        </button>
                      );
                    })}
                  </div>

                  {/* Lưới thumbnail ảnh mẫu nhanh */}
                  <div className="grid grid-cols-4 sm:grid-cols-6 lg:grid-cols-8 gap-2.5 max-h-56 overflow-y-auto p-1.5 mb-3 rounded-2xl bg-surface-container-low/70 dark:bg-surface-container/60 border border-outline-variant/30">
                    {AVATAR_PRESETS.filter(
                      (item) => avatarFilter === 'all' || item.category === avatarFilter
                    ).map((preset) => {
                      const selected = avatarUrl.trim() === preset.url;
                      return (
                        <button
                          key={preset.url}
                          type="button"
                          title={preset.label}
                          onClick={() => setAvatarUrl(preset.url)}
                          className={`relative aspect-square rounded-2xl overflow-hidden bg-surface-container-high transition-all focus:outline-none ${
                            selected
                              ? 'ring-2 ring-primary-container ring-offset-2 ring-offset-surface-container-lowest scale-[1.03]'
                              : 'opacity-85 hover:opacity-100 hover:scale-[1.02]'
                          }`}
                        >
                          <img
                            src={preset.url}
                            alt={preset.label}
                            loading="lazy"
                            referrerPolicy="no-referrer"
                            className="w-full h-full object-cover object-top"
                          />
                        </button>
                      );
                    })}
                  </div>

                  <input
                    id="prof-avatarUrl"
                    type="text"
                    maxLength={300}
                    value={avatarUrl}
                    onChange={(e) => setAvatarUrl(e.target.value)}
                    placeholder="Hoặc dán đường dẫn ảnh (https://...) của riêng bạn"
                    className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                  />
                </div>

                {/* ALBUM HÌNH ẢNH BỔ SUNG (TỐI ĐA 5 ẢNH PHỤ) */}
                <div className="pt-2 border-t border-outline-variant/25 space-y-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div>
                      <label className="font-label-md text-label-md text-on-surface block">
                        Album hình ảnh bổ sung ({photoUrls.length}/5 ảnh phụ)
                      </label>
                      <p className="font-body-sm text-[12px] text-on-surface-variant">
                        Hiển thị thành thư viện ảnh khi người khác bấm xem hồ sơ của bạn ở Hôm nay &amp; Khám phá
                      </p>
                    </div>
                    <button
                      type="button"
                      disabled={photoUrls.length >= 5}
                      onClick={() => {
                        const existing = new Set([avatarUrl.trim(), ...photoUrls]);
                        const candidate = AVATAR_PRESETS.find((p) => !existing.has(p.url)) ||
                          pickRandomAvatarPreset(avatarUrl, avatarFilter);
                        if (candidate && !existing.has(candidate.url) && photoUrls.length < 5) {
                          setPhotoUrls((prev) => [...prev, candidate.url]);
                        }
                      }}
                      className="inline-flex items-center gap-1 px-3 py-1.5 rounded-full bg-secondary-container/15 text-secondary font-label-sm text-[11px] font-semibold hover:bg-secondary-container/25 disabled:opacity-40 transition-colors"
                    >
                      <span className="material-symbols-outlined text-[15px]">add_photo_alternate</span>
                      <span>+ Thêm ảnh mẫu</span>
                    </button>
                  </div>

                  {photoUrls.length > 0 && (
                    <div className="grid grid-cols-3 sm:grid-cols-5 gap-2.5">
                      {photoUrls.map((url, idx) => (
                        <div
                          key={`${url}-${idx}`}
                          className="relative group aspect-square rounded-2xl overflow-hidden bg-surface-container-high border border-outline-variant/40"
                        >
                          <img
                            src={url}
                            alt={`Ảnh phụ ${idx + 1}`}
                            referrerPolicy="no-referrer"
                            onClick={() => setLightboxPhoto(url)}
                            className="w-full h-full object-cover object-top cursor-zoom-in"
                          />
                          <button
                            type="button"
                            title="Xóa ảnh này"
                            onClick={() =>
                              setPhotoUrls((prev) => prev.filter((_, i) => i !== idx))
                            }
                            className="absolute top-1.5 right-1.5 w-6 h-6 rounded-full bg-black/70 hover:bg-error text-white flex items-center justify-center text-xs transition-colors"
                          >
                            ✕
                          </button>
                          <button
                            type="button"
                            title="Đặt làm ảnh đại diện chính"
                            onClick={() => {
                              const prevMain = avatarUrl.trim();
                              setAvatarUrl(url);
                              setPhotoUrls((prev) => {
                                const rest = prev.filter((_, i) => i !== idx);
                                return prevMain && prevMain !== url ? [prevMain, ...rest].slice(0, 5) : rest;
                              });
                            }}
                            className="absolute bottom-1.5 inset-x-1.5 py-0.5 rounded-full bg-black/65 hover:bg-primary-container text-white font-label-sm text-[10px] opacity-0 group-hover:opacity-100 transition-opacity"
                          >
                            Đặt ảnh chính
                          </button>
                        </div>
                      ))}
                    </div>
                  )}

                  {photoUrls.length < 5 && (
                    <div className="flex gap-2">
                      <input
                        type="text"
                        maxLength={300}
                        value={newPhotoUrl}
                        onChange={(e) => setNewPhotoUrl(e.target.value)}
                        placeholder="Dán đường dẫn ảnh (https://...) rồi bấm Thêm"
                        className="flex-1 bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-2.5 font-body-sm text-body-sm text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                      />
                      <button
                        type="button"
                        onClick={() => {
                          const clean = newPhotoUrl.trim();
                          if (!clean) return;
                          if (clean === avatarUrl.trim() || photoUrls.includes(clean)) {
                            setNewPhotoUrl('');
                            return;
                          }
                          setPhotoUrls((prev) => [...prev, clean].slice(0, 5));
                          setNewPhotoUrl('');
                        }}
                        className="px-4 py-2.5 rounded-2xl bg-primary-container text-on-primary-container font-label-md text-label-md hover:bg-primary transition-colors shrink-0"
                      >
                        Thêm ảnh
                      </button>
                    </div>
                  )}
                </div>
              </section>

              {/* PHẦN 2: TÙY CHỌN TÌM KIẾM HAI CHIỀU & MỤC TIÊU MỐI QUAN HỆ */}
              <section
                ref={preferencesSectionRef}
                className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30 space-y-4"
              >
                <div className="flex items-center justify-between border-b border-outline-variant/25 pb-3">
                  <div className="flex items-center gap-2.5">
                    <span className="w-8 h-8 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md flex items-center justify-center">
                      2
                    </span>
                    <h2 className="font-headline-sm text-headline-sm text-on-surface">
                      Tùy Chọn Tìm Kiếm Hai Chiều & Mục Tiêu (w = 0.15)
                    </h2>
                  </div>
                </div>

                <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
                  <div>
                    <label
                      htmlFor="pref-gender"
                      className="block font-label-md text-label-md text-on-surface mb-1.5"
                    >
                      Muốn kết nối với *
                    </label>
                    <select
                      id="pref-gender"
                      value={preferredGender}
                      onChange={(e) => setPreferredGender(e.target.value as Gender)}
                      className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                    >
                      <option value="ALL">Tất cả mọi người</option>
                      <option value="FEMALE">Nữ</option>
                      <option value="MALE">Nam</option>
                      <option value="OTHER">Khác</option>
                    </select>
                  </div>

                  <div>
                    <label
                      htmlFor="pref-minAge"
                      className="block font-label-md text-label-md text-on-surface mb-1.5"
                    >
                      Độ tuổi từ *
                    </label>
                    <input
                      id="pref-minAge"
                      type="number"
                      min={18}
                      max={99}
                      value={minAgeInput}
                      onChange={(e) => {
                        setMinAgeInput(e.target.value);
                        const parsed = Number(e.target.value);
                        if (!Number.isNaN(parsed) && parsed >= 18 && parsed <= 99) {
                          setMinAge(parsed);
                        }
                      }}
                      className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                    />
                  </div>

                  <div>
                    <label
                      htmlFor="pref-maxAge"
                      className="block font-label-md text-label-md text-on-surface mb-1.5"
                    >
                      Đến tuổi *
                    </label>
                    <input
                      id="pref-maxAge"
                      type="number"
                      min={18}
                      max={99}
                      value={maxAgeInput}
                      onChange={(e) => {
                        setMaxAgeInput(e.target.value);
                        const parsed = Number(e.target.value);
                        if (!Number.isNaN(parsed) && parsed >= 18 && parsed <= 99) {
                          setMaxAge(parsed);
                        }
                      }}
                      className="w-full bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-2xl px-4 py-3 font-body-md text-body-md text-on-surface focus:outline-none focus:ring-2 focus:ring-primary-container/35"
                    />
                  </div>
                </div>

                <div>
                  <span className="block font-label-md text-label-md text-on-surface mb-2">
                    Mục tiêu mối quan hệ của bạn *
                  </span>
                  <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                    {DEFAULT_GOALS.map((gItem) => {
                      const label =
                        catalogGoals.find((cg) => cg.code === gItem.code)?.labelVi ||
                        gItem.labelVi;
                      const active = relationshipGoal === gItem.code;
                      return (
                        <button
                          key={gItem.code}
                          type="button"
                          onClick={() => setRelationshipGoal(gItem.code)}
                          className={`p-4 rounded-2xl border text-left flex items-start gap-3 transition-all ${
                            active
                              ? 'bg-primary-container/10 border-primary-container dark:border-primary shadow-sm'
                              : 'bg-surface-container-low dark:bg-surface-container border-outline-variant/35 hover:border-outline'
                          }`}
                        >
                          <div
                            className={`w-10 h-10 rounded-full flex items-center justify-center shrink-0 ${
                              active
                                ? 'bg-primary-container text-on-primary-container'
                                : 'bg-surface-container-highest text-on-surface-variant'
                            }`}
                          >
                            <span className="material-symbols-outlined text-[20px]">
                              {gItem.icon}
                            </span>
                          </div>
                          <div>
                            <span className="font-label-lg text-label-lg text-on-surface block">
                              {label}
                            </span>
                            <span className="font-body-sm text-[12px] text-on-surface-variant">
                              {gItem.desc}
                            </span>
                          </div>
                        </button>
                      );
                    })}
                  </div>
                </div>
              </section>

              {/* PHẦN 3: SỞ THÍCH CHUẨN HÓA IDF (w = 0.30) */}
              <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30 space-y-4">
                <div className="flex flex-wrap items-center justify-between gap-2 border-b border-outline-variant/25 pb-3">
                  <div className="flex items-center gap-2.5">
                    <span className="w-8 h-8 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md flex items-center justify-center">
                      3
                    </span>
                    <div>
                      <h2 className="font-headline-sm text-headline-sm text-on-surface">
                        Sở Thích Cá Nhân Chuẩn Hóa IDF (w = 0.30)
                      </h2>
                      <p className="font-body-sm text-[12px] text-on-surface-variant">
                        Sở thích càng đặc trưng càng có trọng số IDF cao khi ghép đôi
                      </p>
                    </div>
                  </div>
                  <span className="px-3 py-1 rounded-full bg-secondary-container/20 text-secondary font-label-sm text-label-sm">
                    Đã chọn {selectedCodes.length} (tối thiểu 3)
                  </span>
                </div>

                <div className="flex flex-wrap gap-2">
                  {catalogInterests.map((item) => {
                    const normCode = item.code.toLowerCase();
                    const isSelected = selectedCodes.includes(normCode);
                    return (
                      <button
                        key={item.code}
                        type="button"
                        onClick={() => toggleInterestCode(normCode)}
                        className={`px-3.5 py-2 rounded-full font-label-md text-label-md flex items-center gap-1.5 border transition-all ${
                          isSelected
                            ? 'bg-primary-container text-on-primary-container border-primary-container shadow-sm'
                            : 'bg-surface-container-low dark:bg-surface-container text-on-surface-variant border-outline-variant/40 hover:text-on-surface'
                        }`}
                      >
                        <span className="material-symbols-outlined text-[16px]">
                          {isSelected ? 'check' : getInterestIcon(normCode)}
                        </span>
                        <span>{item.nameVi}</span>
                      </button>
                    );
                  })}

                  {customSelectedCodes.map((code) => (
                    <button
                      key={code}
                      type="button"
                      onClick={() => toggleInterestCode(code)}
                      className="px-3.5 py-2 rounded-full bg-secondary-container text-on-secondary-container font-label-md text-label-md flex items-center gap-1.5 shadow-sm"
                    >
                      <span className="material-symbols-outlined text-[16px]">check</span>
                      <span>{code}</span>
                    </button>
                  ))}
                </div>

                <div className="flex gap-2 pt-1">
                  <input
                    type="text"
                    maxLength={40}
                    value={customInterestInput}
                    onChange={(e) => setCustomInterestInput(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') {
                        e.preventDefault();
                        handleAddCustomInterest();
                      }
                    }}
                    placeholder="Thêm mã sở thích khác (VD: tennis, astronomy, jazz...)"
                    className="flex-1 bg-surface-container-low dark:bg-surface-container border border-outline-variant/50 rounded-full px-4 py-2.5 font-body-sm text-body-sm text-on-surface placeholder:text-outline focus:outline-none focus:ring-2 focus:ring-primary-container/30"
                  />
                  <button
                    type="button"
                    onClick={handleAddCustomInterest}
                    className="px-5 py-2.5 rounded-full bg-surface-container-high hover:bg-primary-container hover:text-on-primary-container font-label-md text-label-md text-on-surface transition-colors"
                  >
                    Thêm
                  </button>
                </div>
              </section>

              {/* PHẦN 4: BẢNG HỎI PHONG CÁCH SỐNG & TƯƠNG THÍCH (w = 0.20) */}
              <section className="bg-surface-container-lowest dark:bg-surface-container-low rounded-3xl p-6 sm:p-7 shadow-editorial-card border border-outline-variant/30 space-y-4">
                <div className="flex flex-wrap items-center justify-between gap-2 border-b border-outline-variant/25 pb-3">
                  <div className="flex items-center gap-2.5">
                    <span className="w-8 h-8 rounded-full bg-primary-container text-on-primary-container font-label-md text-label-md flex items-center justify-center">
                      4
                    </span>
                    <div>
                      <h2 className="font-headline-sm text-headline-sm text-on-surface">
                        Bảng Hỏi Phong Cách Sống & Tương Thích ({answeredCount}/{totalQuestions})
                      </h2>
                      <p className="font-body-sm text-[12px] text-on-surface-variant">
                        Chọn câu trả lời của bạn và mức độ quan trọng (1x / 2x / 3x) với đối phương
                      </p>
                    </div>
                  </div>
                </div>

                <div className="space-y-4">
                  {catalogQuestions.map((q, qIdx) => {
                    const currentAns = answersByCode[q.code];
                    const activeWeight = currentAns?.importanceWeight ?? 2;

                    return (
                      <div
                        key={q.code}
                        className="p-4 sm:p-5 rounded-2xl bg-surface-container-low dark:bg-surface-container border border-outline-variant/35 space-y-3"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex items-center gap-2">
                            <span className="px-2.5 py-0.5 rounded-full bg-primary-container/15 text-primary-container dark:text-primary font-label-sm text-label-sm">
                              Câu {qIdx + 1}
                            </span>
                            <strong className="font-label-lg text-label-lg text-on-surface">
                              {q.titleVi}
                            </strong>
                          </div>

                          <div className="flex items-center gap-1 bg-surface-container-lowest p-1 rounded-full border border-outline-variant/35">
                            <span className="font-label-sm text-[10.5px] text-outline pl-2 pr-1">
                              Độ quan trọng:
                            </span>
                            {IMPORTANCE_OPTIONS.map((imp) => (
                              <button
                                key={imp.value}
                                type="button"
                                title={imp.label}
                                onClick={() => setQuestionImportance(q.code, imp.value)}
                                className={`px-2.5 py-1 rounded-full font-label-sm text-[11px] transition-all ${
                                  activeWeight === imp.value
                                    ? 'bg-secondary-container text-on-secondary-container shadow-sm'
                                    : 'text-on-surface-variant hover:text-on-surface'
                                }`}
                              >
                                {imp.short}
                              </button>
                            ))}
                          </div>
                        </div>

                        <p className="font-body-md text-body-md text-on-surface font-medium">
                          {q.promptVi}
                        </p>

                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                          {q.options.map((opt) => {
                            const checked = currentAns?.answerValue === opt.value;
                            return (
                              <button
                                key={opt.value}
                                type="button"
                                onClick={() => setQuestionAnswerValue(q.code, opt.value)}
                                className={`p-3 rounded-xl border text-left flex items-center gap-2.5 transition-all ${
                                  checked
                                    ? 'bg-primary-container text-on-primary-container border-primary-container shadow-sm'
                                    : 'bg-surface-container-lowest text-on-surface border-outline-variant/40 hover:border-primary-container/50'
                                }`}
                              >
                                <span
                                  className={`w-6 h-6 rounded-full font-label-sm text-[11px] flex items-center justify-center shrink-0 ${
                                    checked
                                      ? 'bg-white/20 text-white'
                                      : 'bg-surface-container-high text-on-surface-variant'
                                  }`}
                                >
                                  {opt.value}
                                </span>
                                <span className="font-body-sm text-body-sm">{opt.labelVi}</span>
                              </button>
                            );
                          })}
                        </div>
                      </div>
                    );
                  })}
                </div>
              </section>

              {/* SUBMIT BAR */}
              <div className="flex flex-col sm:flex-row items-center gap-3 pt-1">
                <button
                  type="button"
                  onClick={() => setActiveTab('showcase')}
                  className="w-full sm:w-auto min-h-[48px] px-6 py-3 rounded-full bg-surface-container-low hover:bg-surface-container-high text-on-surface font-label-lg text-label-lg border border-outline-variant/40 transition-colors"
                >
                  Xem tổng quan
                </button>
                <button
                  type="submit"
                  disabled={updateMutation.isPending}
                  className="w-full flex-1 min-h-[48px] px-8 py-3.5 rounded-full bg-gradient-to-r from-primary-container to-indigo-600 hover:opacity-95 text-on-primary-container font-label-lg text-label-lg shadow-editorial-float flex items-center justify-center gap-2 disabled:opacity-60 transition-all"
                >
                  <span className="material-symbols-outlined text-[20px]">save</span>
                  <span>
                    {updateMutation.isPending
                      ? 'Đang lưu hồ sơ & tính điểm S(A,B)...'
                      : 'Lưu Toàn Bộ Hồ Sơ & Tiêu Chí Tương Hợp'}
                  </span>
                </button>
              </div>
            </form>
          )}

          {/* Vùng nguy hiểm: Xóa vĩnh viễn tài khoản */}
          <section className="bg-error-container/25 rounded-3xl p-6 border border-error/30 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h3 className="font-headline-sm text-headline-sm text-error flex items-center gap-1.5">
                  <span className="material-symbols-outlined text-[20px]">warning</span>
                  <span>Vùng nguy hiểm — Xóa tài khoản</span>
                </h3>
                <p className="font-body-sm text-body-sm text-on-surface-variant mt-0.5">
                  Xóa vĩnh viễn hồ sơ, lượt ghép đôi, lịch sử tin nhắn và toàn bộ tệp ảnh đính kèm trên máy chủ.
                </p>
              </div>
              <button
                type="button"
                onClick={() => {
                  setDeleteConfirmText('');
                  setDeleteModalOpen((v) => !v);
                }}
                className="px-4 py-2 rounded-full bg-error text-on-error font-label-md text-label-md shadow-sm"
              >
                Xóa tài khoản
              </button>
            </div>

            {deleteModalOpen && (
              <div className="pt-3 border-t border-error/25 flex flex-col sm:flex-row gap-2.5 items-stretch sm:items-center">
                <input
                  type="text"
                  value={deleteConfirmText}
                  onChange={(e) => setDeleteConfirmText(e.target.value)}
                  placeholder='Nhập chữ "XOA" để xác nhận xóa vĩnh viễn'
                  className="flex-1 bg-surface-container-lowest border border-error/40 rounded-full px-4 py-2 font-body-sm text-body-sm text-on-surface focus:outline-none"
                />
                <button
                  type="button"
                  disabled={
                    deleteConfirmText.trim().toUpperCase() !== 'XOA' ||
                    deleteAccountMutation.isPending
                  }
                  onClick={() => deleteAccountMutation.mutate()}
                  className="px-5 py-2 rounded-full bg-error text-on-error font-label-md text-label-md disabled:opacity-45"
                >
                  {deleteAccountMutation.isPending ? 'Đang xóa...' : 'Xác nhận xóa vĩnh viễn'}
                </button>
              </div>
            )}
          </section>
        </div>
      </div>

      {/* Lightbox xem ảnh phóng to */}
      {lightboxPhoto && (
        <div
          className="fixed inset-0 z-[70] bg-black/90 backdrop-blur-md flex items-center justify-center p-4"
          onClick={() => setLightboxPhoto(null)}
        >
          <button
            type="button"
            onClick={() => setLightboxPhoto(null)}
            aria-label="Đóng ảnh phóng to"
            className="absolute top-5 right-5 w-11 h-11 rounded-full bg-white/15 hover:bg-white/25 text-white flex items-center justify-center transition-colors"
          >
            <span className="material-symbols-outlined">close</span>
          </button>
          <img
            src={lightboxPhoto}
            alt="Ảnh hồ sơ phóng to"
            referrerPolicy="no-referrer"
            className="max-w-full max-h-[88vh] rounded-2xl object-contain shadow-2xl"
            onClick={(e) => e.stopPropagation()}
          />
        </div>
      )}
    </div>
  );
};
