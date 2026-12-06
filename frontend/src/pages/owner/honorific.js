/** 가린 손님 이름 + '님'. 이름이 이미 '님'으로 끝나면(예: '시***님') 더 붙이지 않고, 이름이 없으면 '손님' */
export const honorific = (maskedName) => (!maskedName ? '손님' : maskedName.endsWith('님') ? maskedName : `${maskedName}님`);
