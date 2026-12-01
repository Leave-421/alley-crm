package com.alleycrm.account;

import com.alleycrm.customer.CustomerService.MemberInfo;

/** 회원정보(G-10, FR-AUTH-02). 계약: CONTRACTS_API 1절 「회원정보」. */
record ProfileResponse(String loginId, String name, String gender, String ageGroup) {

    static ProfileResponse of(AccountPrincipal me, MemberInfo info) {
        return new ProfileResponse(me.loginId(), info.name(), info.gender(), info.ageGroup());
    }
}
