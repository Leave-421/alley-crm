import { Link, matchPath, NavLink, useLocation } from 'react-router';
import { motion } from 'motion/react';
import Logo from '@/components/Logo/Logo.jsx';
import TabIcon from '@/layouts/TabIcon.jsx';
import styles from './Sidebar.module.css';

/**
 * 넓은 화면(1024px~)의 왼쪽 메뉴. menu.sidebar의 묶음마다 아이콘 · 이름을 두고, 그 아래 묶음의 화면을 모두 늘어놓는다.
 * 지금 화면은 진한 바탕 · 굵은 글자 · aria-current로 함께 표시한다(색만으로 나누지 않음, NFR-11).
 * item.also: 이 주소들에서도 같이 켠다(예: 오늘 예약 → 예약 상세). 폰에서는 CSS로 숨기고 하단 탭을 쓴다.
 */
export default function Sidebar({ menu, unread }) {
  const { pathname } = useLocation();
  return (
    <aside className={styles.sidebar} aria-label={menu.areaChip ? `${menu.areaChip} 메뉴` : '주 메뉴'}>
      <div className={styles.panel}>
        {/* 로고: 어두운 판 안 맨 위. 판이 어두워 버건디 부분을 크림색으로 바꾼 밝은 버전(tone="light")을 쓴다 */}
        <div className={menu.areaChip ? `${styles.brand} ${styles.brandWithArea}` : styles.brand}>
          <Logo className={styles.logo} tone="light" stacked />
          {menu.areaChip && <span className={styles.area}>{menu.areaChip}</span>}
        </div>

      <nav className={styles.nav}>
        {menu.sidebar.map((group) => {
          const single = group.items.length === 1;
          return (
            <section key={group.label} className={styles.group} aria-label={group.label}>
              {single ? (
                <Item item={group.items[0]} pathname={pathname} icon={group.icon} />
              ) : (
                <>
                  <h2 className={styles.groupTitle}>{group.label}</h2>
                  <ul className={styles.items}>
                    {group.items.map((item) => (
                      <li key={item.to}>
                        <Item item={item} pathname={pathname} />
                      </li>
                    ))}
                  </ul>
                </>
              )}
            </section>
          );
        })}
      </nav>

      <div className={styles.footer}>
        {menu.notificationsTo && (
          <NavLink to={menu.notificationsTo} className={({ isActive }) => (isActive ? `${styles.link} ${styles.top} ${styles.active}` : `${styles.link} ${styles.top}`)}>
            <TabIcon name="bell" size={16} className={styles.groupIcon} />
            <span>알림함</span>
            {unread > 0 && (
              <span className={styles.count} aria-label={`안 읽은 알림 ${unread}개`}>
                {unread > 99 ? '99+' : unread}
              </span>
            )}
          </NavLink>
        )}
        <Link to="/demo" className={`${styles.link} ${styles.top}`}>
          <TabIcon name="person" size={16} className={styles.groupIcon} />
          <span>역할 전환(시연 도구)</span>
        </Link>
      </div>
      </div>
    </aside>
  );
}

/** 메뉴 한 줄. icon이 있으면 묶음 자체가 한 화면인 줄(아이콘 + 이름), 없으면 묶음 아래 하위 줄 */
function Item({ item, pathname, icon }) {
  const alsoActive = (item.also ?? []).some((path) => matchPath({ path, end: false }, pathname));
  const base = icon ? `${styles.link} ${styles.top}` : `${styles.link} ${styles.sub}`;
  const content = (isActive) => (
    <>
      {isActive && (
        <motion.span
          layoutId="sidebar-active"
          className={styles.pill}
          transition={{ type: 'spring', stiffness: 420, damping: 34 }}
        />
      )}
      {icon && <TabIcon name={icon} size={16} className={styles.groupIcon} />}
      <span>{item.label}</span>
    </>
  );
  // NavLink는 aria-current를 자기 판정으로 덮어써서, also로 켤 때는 Link로 그린다(BottomTabs와 같은 방식)
  return alsoActive ? (
    <Link to={item.to} aria-current="page" className={`${base} ${styles.active}`}>
      {content(true)}
    </Link>
  ) : (
    <NavLink to={item.to} end={item.end} className={({ isActive }) => (isActive ? `${base} ${styles.active}` : base)}>
      {({ isActive }) => content(isActive)}
    </NavLink>
  );
}
