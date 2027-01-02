#include "combo.h"

enum {
    UNIT_NONE = 255,
    VALIDATE_STACK_MAX = 32,
};

typedef struct {
    uint8_t first_raw;
    uint8_t second_raw;
    uint8_t canon_first;
    uint8_t canon_second;
    int8_t parent;
    bool has_children;
    combo_kind_t kind;
} cluster_unit_t;

typedef struct {
    const combo_raw_press_t *raw;
    const cluster_unit_t *units;
    uint8_t unit_count;
} cluster_ctx_t;

typedef struct {
    const char *src;
    size_t len;
    size_t pos;
    combo_t *out;
} parser_t;

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- monotonic delta (later, earlier) */
static uint64_t time_diff_u64(int64_t later, int64_t earlier) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    if (later <= earlier) {
        return 0u;
    }
    return (uint64_t)later - (uint64_t)earlier;
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- symmetric difference */
static uint64_t abs_diff_u64(int64_t a, int64_t b) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    if (a >= b) {
        return (uint64_t)a - (uint64_t)b;
    }
    return (uint64_t)b - (uint64_t)a;
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- symmetric comparison */
static bool press_equal(const combo_press_t *a, const combo_press_t *b) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    return a->key == b->key && a->kind == b->kind && a->depth == b->depth &&
           a->with_previous == b->with_previous;
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- public symmetric comparison */
bool combo_equal(const combo_t *a, const combo_t *b) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    if (a == NULL || b == NULL) {
        return false;
    }
    if (a->len != b->len || a->len > COMBO_MAX_PRESSES) {
        return false;
    }
    for (uint8_t i = 0; i < a->len; i++) {
        if (!press_equal(&a->presses[i], &b->presses[i])) {
            return false;
        }
    }
    return true;
}

/* Single source of truth for canonical structural validity, shared by
 * combo_validate_presses, combo_format, combo_parse, and combo_recognizer_set_target. */
static bool combo_structure_valid(const combo_press_t *presses, size_t len) {
    if (len == 0u) {
        return true;
    }
    if (presses == NULL) {
        return false;
    }

    int32_t anc_key1[VALIDATE_STACK_MAX] = {0};
    int32_t anc_key2[VALIDATE_STACK_MAX] = {0};
    uint8_t anc_count[VALIDATE_STACK_MAX] = {0};
    uint8_t prev_depth = 0;

    for (size_t i = 0; i < len; i++) {
        const combo_press_t *cur = &presses[i];
        if (cur->key < COMBO_KEY_MIN || cur->key > COMBO_KEY_MAX) {
            return false;
        }
        if (cur->kind != COMBO_CLICK && cur->kind != COMBO_HOLD) {
            return false;
        }
        if (cur->depth >= COMBO_MAX_PRESSES || cur->depth >= VALIDATE_STACK_MAX) {
            return false;
        }

        uint8_t d = cur->depth;
        if (i == 0u) {
            if (d != 0u || cur->with_previous) {
                return false;
            }
        } else if (d > prev_depth) {
            if (d != (uint8_t)(prev_depth + 1u) || cur->with_previous ||
                presses[i - 1u].kind != COMBO_HOLD) {
                return false;
            }
        } else if (d < prev_depth) {
            if (cur->with_previous) {
                return false;
            }
        } else if (cur->with_previous) {
            const combo_press_t *prev = &presses[i - 1u];
            if (prev->with_previous || prev->key >= cur->key || prev->kind != cur->kind) {
                return false;
            }
        }

        if (cur->with_previous) {
            anc_key2[d] = cur->key;
            anc_count[d] = 2u;
        } else {
            anc_key1[d] = cur->key;
            anc_key2[d] = 0;
            anc_count[d] = 1u;
        }

        if (d > 0u) {
            uint8_t parent = (uint8_t)(d - 1u);
            if (anc_count[parent] == 1u) {
                /* A single parent stays held across all of its direct children. */
                if (cur->key == anc_key1[parent]) {
                    return false;
                }
            } else {
                int32_t p1 = anc_key1[parent];
                int32_t p2 = anc_key2[parent];
                /* Both members of a pair cannot be simultaneously re-pressed inside it. */
                if (cur->with_previous && presses[i - 1u].key == p1 && cur->key == p2) {
                    return false;
                }
                /* Once a direct child unit of a pair finishes, check the 300ms/380ms ceiling:
                 * a childless HOLD containing a member of the direct parent pair is impossible. */
                bool unit_ends = (i + 1u == len) || !presses[i + 1u].with_previous ||
                                 presses[i + 1u].depth != d;
                if (unit_ends) {
                    bool has_child = (i + 1u < len) && (presses[i + 1u].depth == (uint8_t)(d + 1u));
                    if (!has_child && cur->kind == COMBO_HOLD) {
                        bool reuses_parent = (anc_key1[d] == p1 || anc_key1[d] == p2);
                        if (anc_count[d] == 2u && (anc_key2[d] == p1 || anc_key2[d] == p2)) {
                            reuses_parent = true;
                        }
                        if (reuses_parent) {
                            return false;
                        }
                    }
                }
            }
        }

        prev_depth = d;
    }

    return true;
}

static bool emit_char(char *buf, size_t cap, size_t *pos, char ch) {
    if (*pos + 1u >= cap) {
        return false;
    }
    buf[*pos] = ch;
    (*pos)++;
    return true;
}

static bool emit_key(char *buf, size_t cap, size_t *pos, int32_t key) {
    if (key < COMBO_KEY_MIN || key > COMBO_KEY_MAX) {
        return false;
    }
    char digits[8];
    size_t count = 0;
    uint32_t val = (uint32_t)key;
    while (val > 0u) {
        digits[count++] = (char)('0' + (val % 10u));
        val /= 10u;
    }
    while (count > 0u) {
        count--;
        if (!emit_char(buf, cap, pos, digits[count])) {
            return false;
        }
    }
    return true;
}

static int format_fail(char *buf, size_t cap) {
    if (buf != NULL && cap > 0u) {
        buf[0] = '\0';
    }
    return -1;
}

int combo_format(const combo_t *combo, char *buf, size_t cap) {
    if (combo == NULL || buf == NULL || cap == 0u || combo->len > COMBO_MAX_PRESSES ||
        !combo_structure_valid(combo->presses, combo->len)) {
        return format_fail(buf, cap);
    }
    if (combo->len == 0u) {
        buf[0] = '\0';
        return 0;
    }

    size_t pos = 0;
    uint8_t prev_depth = 0;
    for (uint8_t i = 0; i < combo->len; i++) {
        const combo_press_t *cur = &combo->presses[i];
        if (i > 0u) {
            if (cur->depth > prev_depth) {
                if (!emit_char(buf, cap, &pos, '(')) {
                    return format_fail(buf, cap);
                }
            } else if (cur->depth < prev_depth) {
                for (uint8_t d = cur->depth; d < prev_depth; d++) {
                    if (!emit_char(buf, cap, &pos, ')')) {
                        return format_fail(buf, cap);
                    }
                }
                if (!emit_char(buf, cap, &pos, ',')) {
                    return format_fail(buf, cap);
                }
            } else if (cur->with_previous) {
                if (!emit_char(buf, cap, &pos, '+')) {
                    return format_fail(buf, cap);
                }
            } else {
                if (!emit_char(buf, cap, &pos, ',')) {
                    return format_fail(buf, cap);
                }
            }
        }

        if (!emit_key(buf, cap, &pos, cur->key)) {
            return format_fail(buf, cap);
        }
        char kind_ch = (cur->kind == COMBO_HOLD) ? 'h' : 'c';
        if (!emit_char(buf, cap, &pos, kind_ch)) {
            return format_fail(buf, cap);
        }
        prev_depth = cur->depth;
    }

    for (uint8_t d = 0; d < prev_depth; d++) {
        if (!emit_char(buf, cap, &pos, ')')) {
            return format_fail(buf, cap);
        }
    }
    buf[pos] = '\0';
    return (int)pos;
}

static bool parse_press_token(parser_t *p, int32_t *out_key, combo_kind_t *out_kind) {
    if (p->pos >= p->len) {
        return false;
    }
    char first = p->src[p->pos];
    if (first < '1' || first > '9') {
        return false;
    }
    uint32_t val = 0;
    while (p->pos < p->len && p->src[p->pos] >= '0' && p->src[p->pos] <= '9') {
        uint32_t digit = (uint32_t)(p->src[p->pos] - '0');
        val = val * 10u + digit;
        if (val > COMBO_KEY_MAX) {
            return false;
        }
        p->pos++;
    }
    if (val < COMBO_KEY_MIN || p->pos >= p->len) {
        return false;
    }
    char kind_ch = p->src[p->pos];
    if (kind_ch == 'c') {
        *out_kind = COMBO_CLICK;
    } else if (kind_ch == 'h') {
        *out_kind = COMBO_HOLD;
    } else {
        return false;
    }
    p->pos++;
    *out_key = (int32_t)val;
    return true;
}

static bool parse_list(parser_t *p, uint8_t depth) {
    if (depth >= COMBO_MAX_PRESSES) {
        return false;
    }

    for (;;) {
        int32_t k1 = 0;
        combo_kind_t kind1 = COMBO_CLICK;
        if (!parse_press_token(p, &k1, &kind1) || p->out->len >= COMBO_MAX_PRESSES) {
            return false;
        }
        p->out->presses[p->out->len++] = (combo_press_t){
            .key = k1,
            .kind = kind1,
            .depth = depth,
            .with_previous = false,
        };

        if (p->pos < p->len && p->src[p->pos] == '+') {
            p->pos++;
            int32_t k2 = 0;
            combo_kind_t kind2 = COMBO_CLICK;
            if (!parse_press_token(p, &k2, &kind2) || k1 >= k2 || kind1 != kind2 ||
                p->out->len >= COMBO_MAX_PRESSES) {
                return false;
            }
            p->out->presses[p->out->len++] = (combo_press_t){
                .key = k2,
                .kind = kind2,
                .depth = depth,
                .with_previous = true,
            };
            if (p->pos < p->len && p->src[p->pos] == '+') {
                return false;
            }
        }

        if (p->pos < p->len && p->src[p->pos] == '(') {
            if (kind1 != COMBO_HOLD) {
                return false;
            }
            p->pos++;
            if (!parse_list(p, (uint8_t)(depth + 1u))) {
                return false;
            }
            if (p->pos >= p->len || p->src[p->pos] != ')') {
                return false;
            }
            p->pos++;
        }

        if (p->pos < p->len && p->src[p->pos] == ',') {
            p->pos++;
            continue;
        }
        break;
    }

    return true;
}

bool combo_parse(const char *text, size_t text_len, combo_t *out) {
    if (out == NULL) {
        return false;
    }
    *out = (combo_t){0};
    if (text == NULL || text_len == 0u || text_len >= COMBO_TEXT_MAX) {
        return false;
    }

    parser_t p = {
        .src = text,
        .len = text_len,
        .pos = 0,
        .out = out,
    };
    if (!parse_list(&p, 0u) || p.pos != p.len || out->len < COMBO_MIN_PRESSES ||
        out->len > COMBO_MAX_PRESSES || !combo_structure_valid(out->presses, out->len)) {
        *out = (combo_t){0};
        return false;
    }
    return true;
}

uint32_t combo_validate_presses(const combo_press_t *presses, size_t len) {
    uint32_t flags = COMBO_VALID_OK;
    if (len < COMBO_MIN_PRESSES) {
        flags |= COMBO_ERR_TOO_SHORT;
    }
    if (len > COMBO_MAX_PRESSES) {
        flags |= COMBO_ERR_TOO_LONG;
    }
    if (len == 0u) {
        return flags;
    }
    if (presses == NULL || !combo_structure_valid(presses, len)) {
        return flags | COMBO_ERR_INVALID;
    }

    if (len >= COMBO_MIN_PRESSES) {
        bool all_same_clicks = true;
        int32_t first_key = presses[0].key;
        for (size_t i = 0; i < len; i++) {
            if (presses[i].kind != COMBO_CLICK || presses[i].key != first_key) {
                all_same_clicks = false;
                break;
            }
        }
        if (all_same_clicks) {
            flags |= COMBO_WARN_SAME_KEY_CLICKS;
        }
    }

    int32_t stack_key1[VALIDATE_STACK_MAX] = {0};
    int32_t stack_key2[VALIDATE_STACK_MAX] = {0};
    uint8_t stack_cnt[VALIDATE_STACK_MAX] = {0};
    for (size_t i = 0; i < len; i++) {
        uint8_t d = presses[i].depth;
        if (presses[i].with_previous) {
            stack_key2[d] = presses[i].key;
            stack_cnt[d] = 2u;
        } else {
            stack_key1[d] = presses[i].key;
            stack_key2[d] = 0;
            stack_cnt[d] = 1u;
        }
        bool has_power = false;
        bool has_voldown = false;
        for (uint8_t k = 0; k <= d; k++) {
            if (stack_cnt[k] >= 1u) {
                if (stack_key1[k] == COMBO_KEY_POWER) {
                    has_power = true;
                }
                if (stack_key1[k] == COMBO_KEY_VOLUMEDOWN) {
                    has_voldown = true;
                }
            }
            if (stack_cnt[k] == 2u) {
                if (stack_key2[k] == COMBO_KEY_POWER) {
                    has_power = true;
                }
                if (stack_key2[k] == COMBO_KEY_VOLUMEDOWN) {
                    has_voldown = true;
                }
            }
        }
        if (has_power && has_voldown) {
            flags |= COMBO_WARN_SCREENSHOT;
            break;
        }
    }

    return flags;
}

uint32_t combo_validate(const combo_t *combo) {
    if (combo == NULL) {
        return COMBO_ERR_TOO_SHORT;
    }
    if (combo->len > COMBO_MAX_PRESSES) {
        uint32_t flags = combo_validate_presses(combo->presses, COMBO_MAX_PRESSES);
        return flags | COMBO_ERR_TOO_LONG;
    }
    return combo_validate_presses(combo->presses, combo->len);
}

static int8_t find_enclosing_unit(const cluster_ctx_t *ctx, uint8_t raw_idx) {
    for (int k = (int)ctx->unit_count - 1; k >= 0; k--) {
        uint8_t a = ctx->units[k].first_raw;
        uint8_t b = ctx->units[k].second_raw;
        if (ctx->raw[raw_idx].down_seq < ctx->raw[a].up_seq &&
            ctx->raw[a].up_ms >= ctx->raw[raw_idx].up_ms) {
            return (int8_t)k;
        }
        if (b != UNIT_NONE && ctx->raw[raw_idx].down_seq < ctx->raw[b].up_seq &&
            ctx->raw[b].up_ms >= ctx->raw[raw_idx].up_ms) {
            return (int8_t)k;
        }
    }
    return -1;
}

static void emit_unit(const cluster_ctx_t *ctx, uint8_t unit_idx, combo_t *out, uint8_t depth) {
    const cluster_unit_t *u = &ctx->units[unit_idx];
    out->presses[out->len++] = (combo_press_t){
        .key = ctx->raw[u->canon_first].key,
        .kind = u->kind,
        .depth = depth,
        .with_previous = false,
    };
    if (u->canon_second != UNIT_NONE) {
        out->presses[out->len++] = (combo_press_t){
            .key = ctx->raw[u->canon_second].key,
            .kind = u->kind,
            .depth = depth,
            .with_previous = true,
        };
    }
    for (uint8_t c = (uint8_t)(unit_idx + 1u); c < ctx->unit_count; c++) {
        if (ctx->units[c].parent == (int8_t)unit_idx) {
            emit_unit(ctx, c, out, (uint8_t)(depth + 1u));
        }
    }
}

static void normalize_cluster(const combo_raw_press_t *raw, uint8_t n, combo_t *out) {
    cluster_unit_t units[COMBO_MAX_PRESSES];
    cluster_ctx_t ctx = {
        .raw = raw,
        .units = units,
        .unit_count = 0,
    };

    uint8_t i = 0;
    while (i < n) {
        int8_t p_cur = find_enclosing_unit(&ctx, i);
        bool can_pair = false;
        if ((uint8_t)(i + 1u) < n) {
            uint8_t next = (uint8_t)(i + 1u);
            int8_t p_next = find_enclosing_unit(&ctx, next);
            if (p_cur == p_next && raw[next].down_seq < raw[i].up_seq &&
                time_diff_u64(raw[next].down_ms, raw[i].down_ms) <= COMBO_TOGETHER_DOWN_MS &&
                abs_diff_u64(raw[next].up_ms, raw[i].up_ms) <= COMBO_TOGETHER_UP_MS) {
                can_pair = true;
            }
        }

        if (can_pair) {
            uint8_t next = (uint8_t)(i + 1u);
            bool ascending = (raw[i].key < raw[next].key);
            units[ctx.unit_count++] = (cluster_unit_t){
                .first_raw = i,
                .second_raw = next,
                .canon_first = ascending ? i : next,
                .canon_second = ascending ? next : i,
                .parent = p_cur,
                .has_children = false,
                .kind = COMBO_CLICK,
            };
            i = (uint8_t)(i + 2u);
        } else {
            units[ctx.unit_count++] = (cluster_unit_t){
                .first_raw = i,
                .second_raw = UNIT_NONE,
                .canon_first = i,
                .canon_second = UNIT_NONE,
                .parent = p_cur,
                .has_children = false,
                .kind = COMBO_CLICK,
            };
            i = (uint8_t)(i + 1u);
        }
    }

    for (uint8_t k = 0; k < ctx.unit_count; k++) {
        if (units[k].parent >= 0) {
            units[(uint8_t)units[k].parent].has_children = true;
        }
    }

    for (uint8_t k = 0; k < ctx.unit_count; k++) {
        uint8_t a = units[k].first_raw;
        uint64_t dur = time_diff_u64(raw[a].up_ms, raw[a].down_ms);
        if (units[k].second_raw != UNIT_NONE) {
            uint8_t b = units[k].second_raw;
            uint64_t dur_b = time_diff_u64(raw[b].up_ms, raw[b].down_ms);
            if (dur_b > dur) {
                dur = dur_b;
            }
        }
        units[k].kind = (units[k].has_children || dur >= COMBO_HOLD_MS) ? COMBO_HOLD : COMBO_CLICK;
    }

    *out = (combo_t){0};
    for (uint8_t k = 0; k < ctx.unit_count; k++) {
        if (units[k].parent < 0) {
            emit_unit(&ctx, k, out, 0u);
        }
    }
}

void combo_recognizer_init(combo_recognizer_t *r) {
    if (r != NULL) {
        *r = (combo_recognizer_t){0};
    }
}

void combo_recognizer_reset(combo_recognizer_t *r) {
    if (r == NULL) {
        return;
    }
    combo_mode_t mode = r->mode;
    bool has_target = r->has_target;
    combo_t target = r->target;
    *r = (combo_recognizer_t){0};
    r->mode = mode;
    r->has_target = has_target;
    r->target = target;
}

static void clear_session_keep_active(combo_recognizer_t *r) {
    r->buf_len = 0;
    r->raw_len = 0;
    r->cluster_seq = 0;
    r->cluster_overflow = false;
    r->has_last_release = false;
    r->last_release_ms = 0;
    if (r->active_len > 0u) {
        r->draining_keys = true;
        for (uint8_t i = 0; i < r->active_len; i++) {
            r->active[i].raw_idx = -1;
        }
    } else {
        r->draining_keys = false;
    }
}

void combo_recognizer_set_target(combo_recognizer_t *r, const combo_t *target) {
    if (r == NULL) {
        return;
    }
    r->mode = COMBO_MODE_MATCH;
    if (target != NULL && target->len >= COMBO_MIN_PRESSES && target->len <= COMBO_MAX_PRESSES &&
        combo_structure_valid(target->presses, target->len)) {
        r->target = *target;
        r->has_target = true;
    } else {
        r->target = (combo_t){0};
        r->has_target = false;
    }
    clear_session_keep_active(r);
}

void combo_recognizer_start_recording(combo_recognizer_t *r) {
    if (r == NULL) {
        return;
    }
    r->mode = COMBO_MODE_RECORD;
    r->has_target = false;
    r->target = (combo_t){0};
    clear_session_keep_active(r);
}

static int find_active_key(const combo_recognizer_t *r, int32_t key) {
    for (uint8_t i = 0; i < r->active_len; i++) {
        if (r->active[i].key == key) {
            return (int)i;
        }
    }
    return -1;
}

static combo_event_t close_cluster(combo_recognizer_t *r) {
    bool overflow = r->cluster_overflow;
    uint8_t raw_count = r->raw_len;
    r->raw_len = 0;
    r->cluster_seq = 0;
    r->cluster_overflow = false;

    if (overflow || raw_count == 0u) {
        if (r->mode == COMBO_MODE_RECORD) {
            return overflow ? COMBO_EVENT_TOO_LONG : COMBO_EVENT_NONE;
        }
        r->buf_len = 0;
        return COMBO_EVENT_NONE;
    }

    combo_t cluster;
    normalize_cluster(r->raw, raw_count, &cluster);

    if (r->mode == COMBO_MODE_RECORD) {
        if ((size_t)r->buf_len + (size_t)cluster.len > COMBO_MAX_PRESSES) {
            return COMBO_EVENT_TOO_LONG;
        }
        for (uint8_t i = 0; i < cluster.len; i++) {
            r->buf[r->buf_len] = cluster.presses[i];
            r->buf_cluster_start[r->buf_len] = (i == 0u);
            r->buf_len++;
        }
        return COMBO_EVENT_RECORDED;
    }

    if ((size_t)r->buf_len + (size_t)cluster.len > COMBO_MAX_PRESSES) {
        uint8_t drop = (uint8_t)((size_t)r->buf_len + (size_t)cluster.len - COMBO_MAX_PRESSES);
        uint8_t keep = (uint8_t)(r->buf_len - drop);
        for (uint8_t i = 0; i < keep; i++) {
            r->buf[i] = r->buf[drop + i];
            r->buf_cluster_start[i] = r->buf_cluster_start[drop + i];
        }
        r->buf_len = keep;
    }
    for (uint8_t i = 0; i < cluster.len; i++) {
        r->buf[r->buf_len] = cluster.presses[i];
        r->buf_cluster_start[r->buf_len] = (i == 0u);
        r->buf_len++;
    }

    if (r->has_target && r->buf_len >= r->target.len) {
        uint8_t start = (uint8_t)(r->buf_len - r->target.len);
        if (r->buf_cluster_start[start]) {
            bool matched = true;
            for (uint8_t j = 0; j < r->target.len; j++) {
                if (!press_equal(&r->buf[start + j], &r->target.presses[j])) {
                    matched = false;
                    break;
                }
            }
            if (matched) {
                r->buf_len = 0;
                r->has_last_release = false;
                r->last_release_ms = 0;
                return COMBO_EVENT_MATCH;
            }
        }
    }

    return COMBO_EVENT_NONE;
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- public feed(time_ms, key, is_down) API */
combo_event_t combo_recognizer_feed(combo_recognizer_t *r, int64_t time_ms, int32_t key,
                                    bool is_down) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    if (r == NULL || key < COMBO_KEY_MIN || key > COMBO_KEY_MAX) {
        return COMBO_EVENT_NONE;
    }

    int idx = find_active_key(r, key);
    if (is_down) {
        if (idx >= 0 || r->active_len >= COMBO_MAX_ACTIVE_KEYS) {
            return COMBO_EVENT_NONE;
        }
        if (r->has_last_time && time_ms < r->last_time_ms) {
            time_ms = r->last_time_ms;
        }
        r->last_time_ms = time_ms;
        r->has_last_time = true;

        if (r->active_len == 0u && !r->draining_keys) {
            if (r->has_last_release &&
                time_diff_u64(time_ms, r->last_release_ms) > COMBO_RESET_GAP_MS) {
                r->buf_len = 0;
            }
            r->raw_len = 0;
            r->cluster_seq = 0;
            r->cluster_overflow = false;
        }

        int8_t raw_idx = -1;
        if (!r->draining_keys) {
            if (r->raw_len < COMBO_MAX_PRESSES) {
                raw_idx = (int8_t)r->raw_len;
                r->raw[r->raw_len] = (combo_raw_press_t){
                    .key = key,
                    .down_ms = time_ms,
                    .up_ms = time_ms,
                    .down_seq = r->cluster_seq++,
                    .up_seq = 0,
                };
                r->raw_len++;
            } else {
                r->cluster_overflow = true;
            }
        }
        r->active[r->active_len++] = (combo_active_key_t){
            .key = key,
            .raw_idx = raw_idx,
        };
        return COMBO_EVENT_NONE;
    }

    if (idx < 0) {
        return COMBO_EVENT_NONE;
    }
    if (r->has_last_time && time_ms < r->last_time_ms) {
        time_ms = r->last_time_ms;
    }
    r->last_time_ms = time_ms;
    r->has_last_time = true;

    int8_t raw_idx = r->active[(uint8_t)idx].raw_idx;
    for (uint8_t i = (uint8_t)idx; (uint8_t)(i + 1u) < r->active_len; i++) {
        r->active[i] = r->active[i + 1u];
    }
    r->active_len--;

    if (raw_idx >= 0 && !r->draining_keys) {
        r->raw[(uint8_t)raw_idx].up_ms = time_ms;
        r->raw[(uint8_t)raw_idx].up_seq = r->cluster_seq++;
    }

    if (r->active_len > 0u) {
        return COMBO_EVENT_NONE;
    }

    if (r->draining_keys) {
        r->draining_keys = false;
        r->raw_len = 0;
        r->cluster_seq = 0;
        r->cluster_overflow = false;
        return COMBO_EVENT_NONE;
    }

    r->has_last_release = true;
    r->last_release_ms = time_ms;
    return close_cluster(r);
}

void combo_recognizer_recorded(const combo_recognizer_t *r, combo_t *out) {
    if (out == NULL) {
        return;
    }
    *out = (combo_t){0};
    if (r == NULL || r->mode != COMBO_MODE_RECORD) {
        return;
    }
    uint8_t n = (r->buf_len <= COMBO_MAX_PRESSES) ? r->buf_len : COMBO_MAX_PRESSES;
    for (uint8_t i = 0; i < n; i++) {
        out->presses[i] = r->buf[i];
    }
    out->len = n;
}
