package com.alleycrm.store;

import com.alleycrm.common.error.ApiException;
import com.alleycrm.common.error.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 가게 대표 메뉴 공개 조회(C27, #508). 시드가 넣은 {@code store.menu_items} JSON {@code [{"name","price","imageKey"}]}을 읽기만 한다.
 * 가격은 안내용이라 예약금 · 할인 · 수수료 · 정산 계산에 쓰지 않는다.
 */
@Service
public class StoreMenuService {

    private static final Logger log = LoggerFactory.getLogger(StoreMenuService.class);

    /** 메뉴 사진은 프론트 정적 파일(frontend/public/images/menus/). 경로 조작 · 외부 URL을 막으려고 파일 이름 형식만 받는다 */
    static final Pattern IMAGE_KEY = Pattern.compile("^[a-z0-9-]+\\.webp$");
    static final String IMAGE_PATH = "/images/menus/";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    StoreMenuService(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** 참여 가게(승인 · 탈퇴 신청 중)만. 그 밖의 가게 · 없는 가게는 404. 메뉴가 없으면 빈 목록 */
    @Transactional(readOnly = true)
    public List<MenuItemResponse> menuItems(long storeId) {
        List<String> rows = jdbc.query("SELECT menu_items FROM store WHERE id = ? AND join_status IN ('approved', 'withdraw_requested')",
                (rs, i) -> rs.getString("menu_items"), storeId);
        if (rows.isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }
        String raw = rows.get(0);
        return raw == null ? List.of() : parse(storeId, json.readTree(raw));
    }

    /** 저장 순서대로. 이름이 없거나 가격이 음수 · 정수가 아닌 항목은 뺀다 */
    private static List<MenuItemResponse> parse(long storeId, JsonNode root) {
        if (!root.isArray()) {
            log.warn("가게 메뉴가 배열이 아니라 빈 목록으로 응답한다: storeId={}", storeId);
            return List.of();
        }
        List<MenuItemResponse> items = new ArrayList<>();
        for (JsonNode item : root) {
            JsonNode name = item.path("name");
            JsonNode price = item.path("price");
            if (!name.isString() || name.asString().isBlank()) continue;
            boolean noPrice = price.isMissingNode() || price.isNull();
            if (!noPrice && !(price.canConvertToInt() && price.isIntegralNumber() && price.intValue() >= 0)) continue;
            JsonNode key = item.path("imageKey");
            String imageUrl = key.isString() && IMAGE_KEY.matcher(key.asString()).matches() ? IMAGE_PATH + key.asString() : null;
            items.add(new MenuItemResponse(name.asString().strip(), noPrice ? null : price.intValue(), imageUrl));
        }
        return items;
    }

    /** price: 원 단위 안내 가격, 없으면 null(0은 등록값). imageUrl: 프론트 기준 경로, 없으면 null */
    public record MenuItemResponse(String name, Integer price, String imageUrl) {
    }
}
