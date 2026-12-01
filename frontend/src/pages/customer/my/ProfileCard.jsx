import { useEffect, useId, useState } from 'react';
import { ApiError } from '@/api/client.js';
import { AGE_GROUPS, GENDERS, SIGNUP_RULES, getMyProfile, updateMyProfile } from '@/api/auth.js';
import TextField from '@/components/TextField/TextField.jsx';
import authStyles from '@/pages/auth/Auth.module.css';
import styles from './MyPage.module.css';

const labelOf = (options, value) => options.find((option) => option.value === value)?.label ?? '응답 안 함';

/**
 * 마이(G-10)의 회원정보 확인 · 수정(FR-AUTH-02, C2 후속 #415). 이름 · 성별 · 연령대를 보고 고친다.
 * 수정은 세 칸을 통째로 보낸다(지금 값을 채워 둔 채 시작). 아이디 · 비밀번호 · 전화번호는 바꾸지 않는다.
 * 고친 성별 · 연령대는 지난 예약 집계에도 쓰인다(예약에 따로 저장하지 않음) — 안내로 알린다.
 */
export default function ProfileCard() {
  const id = useId();
  const [loaded, setLoaded] = useState(null); // { profile } | { error }
  const [form, setForm] = useState(null); // 수정 중일 때만 { name, gender, ageGroup } ('' = 응답 안 함)
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(null);

  useEffect(() => {
    let active = true;
    getMyProfile()
      .then((profile) => active && setLoaded({ profile }))
      .catch((loadError) => active && setLoaded({ error: loadError }));
    return () => {
      active = false;
    };
  }, []);

  const profile = loaded?.profile;

  async function save(event) {
    event.preventDefault();
    if (saving) return;
    const name = form.name.trim();
    if (name.length < 1 || name.length > SIGNUP_RULES.nameMax) {
      setError(`이름은 1 ~ ${SIGNUP_RULES.nameMax}자로 넣어 주세요.`);
      return;
    }
    setSaving(true);
    setError(null);
    try {
      const updated = await updateMyProfile({ ...form, name });
      setLoaded({ profile: updated });
      setForm(null);
    } catch (saveError) {
      setError(saveError instanceof ApiError && saveError.code === 'invalid' ? '입력값을 확인해 주세요.' : '저장하지 못했어요. 잠시 뒤 다시 시도해 주세요.');
    } finally {
      setSaving(false);
    }
  }

  return (
    <section className={`${styles.card} ${styles.profileCard}`} aria-label="회원정보">
      <div className={styles.profile}>
        <span className={styles.avatar} aria-hidden="true">
          <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
            <circle cx="12" cy="8" r="4" />
            <path d="M4 21a8 8 0 0116 0" />
          </svg>
        </span>
        <div className={styles.profileText}>
          <div className={styles.who}>{profile?.name ?? '회원'}</div>
          <div className={styles.cap}>
            {profile ? `${profile.loginId} · ${labelOf(GENDERS, profile.gender)} · ${labelOf(AGE_GROUPS, profile.ageGroup)}` : loaded?.error ? '회원정보를 불러오지 못했어요.' : '회원정보를 불러오는 중이에요…'}
          </div>
        </div>
        {profile && !form && (
          <button type="button" className={styles.profileEdit} onClick={() => setForm({ name: profile.name, gender: profile.gender ?? '', ageGroup: profile.ageGroup ?? '' })}>
            수정
          </button>
        )}
      </div>

      {form && (
        <form className={styles.profileForm} onSubmit={save} noValidate>
          <TextField
            id={`${id}-name`}
            label="이름"
            autoComplete="name"
            maxLength={SIGNUP_RULES.nameMax}
            value={form.name}
            onChange={(event) => setForm({ ...form, name: event.target.value })}
          />
          <Choices name={`${id}-gender`} legend="성별 (선택)" options={GENDERS} value={form.gender} onChange={(gender) => setForm({ ...form, gender })} />
          <Choices name={`${id}-ageGroup`} legend="연령대 (선택)" options={AGE_GROUPS} value={form.ageGroup} onChange={(ageGroup) => setForm({ ...form, ageGroup })} />
          <p className={styles.cap}>성별 · 연령대는 가게 추천과 익명 집계에만 쓰여요. 바꾸면 지난 예약 집계에도 새 값이 쓰여요.</p>
          {error && (
            <p className={styles.cap} role="alert">
              {error}
            </p>
          )}
          <div className={styles.profileActions}>
            <button type="button" className={styles.profileCancel} disabled={saving} onClick={() => { setForm(null); setError(null); }}>
              취소
            </button>
            <button type="submit" className={styles.profileSave} disabled={saving}>
              {saving ? '저장하는 중…' : '저장'}
            </button>
          </div>
        </form>
      )}
    </section>
  );
}

/** 회원가입과 같은 선택지(+ 응답 안 함) */
function Choices({ name, legend, options, value, onChange }) {
  return (
    <fieldset className={authStyles.fieldset}>
      <legend className={authStyles.legend}>{legend}</legend>
      <div className={authStyles.choices}>
        {[...options, { value: '', label: '응답 안 함' }].map((option) => (
          <label key={option.value || 'none'} className={authStyles.choice}>
            <input type="radio" name={name} value={option.value} checked={value === option.value} onChange={() => onChange(option.value)} />
            <span>{option.label}</span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}
