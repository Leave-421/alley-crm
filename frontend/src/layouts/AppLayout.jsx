import { Link, matchPath, Outlet, useLocation, useMatches } from 'react-router';
import { AnimatePresence, motion } from 'motion/react';
import Logo from '@/components/Logo/Logo.jsx';
import BottomTabs from '@/layouts/BottomTabs.jsx';
import Sidebar from '@/layouts/Sidebar.jsx';
import TabIcon from '@/layouts/TabIcon.jsx';
import { useUnreadCount } from '@/layouts/useUnreadCount.js';
import styles from './AppLayout.module.css';

/**
 * 역할 영역 공통 레이아웃: 머리말(제목 · 역할 표시 · 알림) + 화면 + 하단 탭. 확정 목업의 머리말 · 하단 탭을 따른다.
 * menu.sidebar가 있는 영역(손님 · 사장님 · 상인회)은 넓은 화면(1024px~)에서 왼쪽 사이드바 + 본문 두 단이 되고 하단 탭을 숨긴다.
 * menu는 layouts/menus.js의 CUSTOMER_MENU · OWNER_MENU · ASSOCIATION_MENU 중 하나.
 * 제목은 라우트의 handle.title(가장 안쪽 것), 없으면 menu.defaultTitle.
 * 화면 안에 큰 제목(h1)이 없는 라우트는 handle.headerHeading: true로 머리말 제목을 h1으로 그린다(화면마다 h1 하나 — h1이 있는 화면과 겹치지 않게).
 * 알림 아이콘에는 안 읽은 알림 수 배지(#292, C14 unreadCount)를 붙인다.
 * 오른쪽 끝의 '프로필 · 역할 전환' 아이콘은 시연 도구(/demo, B20)로 간다(확정 목업과 같음).
 */
export default function AppLayout({ menu }) {
  const route = useRouteTitle();
  const title = route?.title ?? menu.defaultTitle;
  const TitleTag = route?.headerHeading ? 'h1' : 'div';
  const unread = useUnreadCount(Boolean(menu.notificationsTo));
  const hasUnread = unread !== null && unread > 0;
  const withSidebar = Boolean(menu.sidebar);
  const group = useSidebarGroup(menu.sidebar);
  return (
    <div className={[styles.shell, withSidebar && styles.withSidebar, withSidebar && !menu.areaChip && styles.narrowSide, menu.areaChip && styles.staff].filter(Boolean).join(' ')}>
      {withSidebar && <Sidebar menu={menu} unread={unread ?? 0} />}
      <div className={styles.main}>
        <header className={styles.header}>
          <TitleTag className={title === menu.defaultTitle ? `${styles.title} ${styles.titleBrand}` : styles.title}>
            {group && group !== title && title !== menu.defaultTitle && <span className={styles.crumbGroup}>{group}</span>}
            {title === menu.defaultTitle ? <Logo className={styles.titleLogo} /> : title}
            {menu.areaChip && <span className={styles.chip}>{menu.areaChip}</span>}
          </TitleTag>
          <div className={styles.headerActions}>
            {menu.notificationsTo && (
              <Link
                to={menu.notificationsTo}
                className={styles.iconButton}
                aria-label={hasUnread ? `알림함, 안 읽은 알림 ${unread}개` : '알림함'}
              >
                <TabIcon name="bell" size={22} />
                {/* 안 읽은 알림 수(#292). 숫자는 화면용, 개수는 aria-label로도 읽어 준다 */}
                <AnimatePresence>
                  {hasUnread && (
                    <motion.span
                      key={unread}
                      className={styles.badge}
                      aria-hidden="true"
                      initial={{ scale: 0.4, opacity: 0 }}
                      animate={{ scale: 1, opacity: 1 }}
                      exit={{ scale: 0.4, opacity: 0 }}
                      transition={{ type: 'spring', stiffness: 520, damping: 18 }}
                    >
                      {unread > 99 ? '99+' : unread}
                    </motion.span>
                  )}
                </AnimatePresence>
              </Link>
            )}
            <Link to="/demo" className={styles.iconButton} aria-label="프로필 · 역할 전환(시연 도구)">
              <TabIcon name="person" size={22} />
            </Link>
          </div>
        </header>
        <div className={`${styles.content} app-content`}>
          <PageTransition />
        </div>
      </div>
      {/* 사이드바가 있는 영역은 넓은 화면에서 하단 탭을 숨긴다(CSS) */}
      <div className={styles.tabs}>
        <BottomTabs tabs={menu.tabs} />
      </div>
    </div>
  );
}

/**
 * 화면을 옮길 때 새 화면이 살짝 올라오며 스며든다.
 * 나가는 화면 애니메이션은 두지 않는다: 나가는 동안에도 그 화면이 새 주소(쿼리)를 읽어 엉뚱한 문구가 잠깐 보이기 때문.
 */
function PageTransition() {
  const { pathname } = useLocation();
  return (
    <motion.div key={pathname} initial={{ opacity: 0, y: 12 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.32, ease: [0.22, 1, 0.36, 1] }}>
      <Outlet />
    </motion.div>
  );
}

/** 지금 화면이 속한 사이드바 묶음 이름(머리말 경로용). 사이드바가 없거나 어느 묶음에도 없으면 null */
function useSidebarGroup(sidebar) {
  const { pathname } = useLocation();
  if (!sidebar) return null;
  const hit = sidebar.find((group) =>
    group.items.some((item) => matchPath({ path: item.to, end: Boolean(item.end) }, pathname) || (item.also ?? []).some((path) => matchPath({ path, end: false }, pathname))),
  );
  return hit?.label ?? null;
}

/** 가장 안쪽 handle.title과 같은 라우트의 headerHeading. 제목이 없으면 null */
function useRouteTitle() {
  const matches = useMatches();
  for (let i = matches.length - 1; i >= 0; i -= 1) {
    const handle = matches[i].handle;
    if (handle?.title) return { title: handle.title, headerHeading: Boolean(handle.headerHeading) };
  }
  return null;
}
