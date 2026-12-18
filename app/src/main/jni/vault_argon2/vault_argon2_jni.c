/*
 * Standalone RFC 9106 Argon2id (v1.3) + BLAKE2b native implementation for YTDLnis Private Vault.
 * Zero external dependencies; multi-lane pthread parallelism; volatile memory zeroization.
 */

#include <jni.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>

#define ARGON2_MAX_MEMORY_KIB 262144U /* 256 MiB upper cap */
#define ARGON2_MAX_TIME_COST  16U     /* 16 iterations upper cap */

/* ============================================================================
 * Secure memory zeroization (cannot be optimized away by clang/gcc)
 * ============================================================================ */
static void secure_wipe(void *ptr, size_t len) {
    if (!ptr || len == 0) return;
    volatile uint8_t *p = (volatile uint8_t *)ptr;
    while (len--) {
        *p++ = 0;
    }
}

static inline uint64_t load64_le(const uint8_t *src) {
    return ((uint64_t)src[0]) |
           ((uint64_t)src[1] << 8) |
           ((uint64_t)src[2] << 16) |
           ((uint64_t)src[3] << 24) |
           ((uint64_t)src[4] << 32) |
           ((uint64_t)src[5] << 40) |
           ((uint64_t)src[6] << 48) |
           ((uint64_t)src[7] << 56);
}

static inline void store32_le(uint8_t *dst, uint32_t w) {
    dst[0] = (uint8_t)(w & 0xff);
    dst[1] = (uint8_t)((w >> 8) & 0xff);
    dst[2] = (uint8_t)((w >> 16) & 0xff);
    dst[3] = (uint8_t)((w >> 24) & 0xff);
}

static inline void store64_le(uint8_t *dst, uint64_t w) {
    dst[0] = (uint8_t)(w & 0xff);
    dst[1] = (uint8_t)((w >> 8) & 0xff);
    dst[2] = (uint8_t)((w >> 16) & 0xff);
    dst[3] = (uint8_t)((w >> 24) & 0xff);
    dst[4] = (uint8_t)((w >> 32) & 0xff);
    dst[5] = (uint8_t)((w >> 40) & 0xff);
    dst[6] = (uint8_t)((w >> 48) & 0xff);
    dst[7] = (uint8_t)((w >> 56) & 0xff);
}

static inline uint64_t rotr64(uint64_t x, unsigned int c) {
    return (x >> c) | (x << (64U - c));
}

/* ============================================================================
 * RFC 7693 BLAKE2b (1..64 byte output)
 * ============================================================================ */
typedef struct {
    uint64_t h[8];
    uint64_t t[2];
    uint64_t f[2];
    uint8_t buf[128];
    size_t buflen;
    size_t outlen;
} blake2b_state;

static const uint64_t BLAKE2B_IV[8] = {
    0x6a09e667f3bcc908ULL, 0xbb67ae8584caa73bULL,
    0x3c6ef372fe94f82bULL, 0xa54ff53a5f1d36f1ULL,
    0x510e527fade682d1ULL, 0x9b05688c2b3e6c1fULL,
    0x1f83d9abfb41bd6bULL, 0x5be0cd19137e2179ULL
};

static const uint8_t BLAKE2B_SIGMA[12][16] = {
    { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 },
    { 14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3 },
    { 11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4 },
    { 7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8 },
    { 9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13 },
    { 2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9 },
    { 12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11 },
    { 13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10 },
    { 6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5 },
    { 10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0 },
    { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 },
    { 14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3 }
};

#define B2B_G(r, i, a, b, c, d) do { \
    a = a + b + m[BLAKE2B_SIGMA[r][2 * i + 0]]; \
    d = rotr64(d ^ a, 32); \
    c = c + d; \
    b = rotr64(b ^ c, 24); \
    a = a + b + m[BLAKE2B_SIGMA[r][2 * i + 1]]; \
    d = rotr64(d ^ a, 16); \
    c = c + d; \
    b = rotr64(b ^ c, 63); \
} while (0)

static void blake2b_compress(blake2b_state *S, const uint8_t block[128]) {
    uint64_t m[16];
    uint64_t v[16];
    for (int i = 0; i < 16; ++i) m[i] = load64_le(block + i * 8);
    for (int i = 0; i < 8; ++i) v[i] = S->h[i];
    v[8]  = BLAKE2B_IV[0];
    v[9]  = BLAKE2B_IV[1];
    v[10] = BLAKE2B_IV[2];
    v[11] = BLAKE2B_IV[3];
    v[12] = BLAKE2B_IV[4] ^ S->t[0];
    v[13] = BLAKE2B_IV[5] ^ S->t[1];
    v[14] = BLAKE2B_IV[6] ^ S->f[0];
    v[15] = BLAKE2B_IV[7] ^ S->f[1];

    for (int r = 0; r < 12; ++r) {
        B2B_G(r, 0, v[0], v[4], v[8],  v[12]);
        B2B_G(r, 1, v[1], v[5], v[9],  v[13]);
        B2B_G(r, 2, v[2], v[6], v[10], v[14]);
        B2B_G(r, 3, v[3], v[7], v[11], v[15]);
        B2B_G(r, 4, v[0], v[5], v[10], v[15]);
        B2B_G(r, 5, v[1], v[6], v[11], v[12]);
        B2B_G(r, 6, v[2], v[7], v[8],  v[13]);
        B2B_G(r, 7, v[3], v[4], v[9],  v[14]);
    }
    for (int i = 0; i < 8; ++i) {
        S->h[i] ^= v[i] ^ v[i + 8];
    }
    secure_wipe(m, sizeof(m));
    secure_wipe(v, sizeof(v));
}

static void blake2b_init(blake2b_state *S, size_t outlen) {
    memset(S, 0, sizeof(*S));
    for (int i = 0; i < 8; ++i) S->h[i] = BLAKE2B_IV[i];
    S->h[0] ^= 0x01010000ULL ^ (uint64_t)outlen;
    S->outlen = outlen;
}

static void blake2b_update(blake2b_state *S, const uint8_t *in, size_t inlen) {
    if (!in || inlen == 0) return;
    size_t left = S->buflen;
    size_t fill = 128 - left;
    if (inlen > fill) {
        S->buflen = 0;
        memcpy(S->buf + left, in, fill);
        S->t[0] += 128;
        if (S->t[0] < 128) S->t[1]++;
        blake2b_compress(S, S->buf);
        in += fill;
        inlen -= fill;
        while (inlen > 128) {
            S->t[0] += 128;
            if (S->t[0] < 128) S->t[1]++;
            blake2b_compress(S, in);
            in += 128;
            inlen -= 128;
        }
    }
    memcpy(S->buf + S->buflen, in, inlen);
    S->buflen += inlen;
}

static void blake2b_final(blake2b_state *S, uint8_t *out) {
    uint8_t buffer[64];
    S->t[0] += S->buflen;
    if (S->t[0] < S->buflen) S->t[1]++;
    S->f[0] = (uint64_t)-1;
    memset(S->buf + S->buflen, 0, 128 - S->buflen);
    blake2b_compress(S, S->buf);
    for (int i = 0; i < 8; ++i) store64_le(buffer + i * 8, S->h[i]);
    memcpy(out, buffer, S->outlen);
    secure_wipe(buffer, sizeof(buffer));
    secure_wipe(S, sizeof(*S));
}

/* Variable-length BLAKE2b hash H' from RFC 9106 Section 3.3 */
static void blake2b_long(uint8_t *out, size_t outlen, const uint8_t *in, size_t inlen) {
    uint8_t outlen_le[4];
    store32_le(outlen_le, (uint32_t)outlen);
    blake2b_state S;
    if (outlen <= 64) {
        blake2b_init(&S, outlen);
        blake2b_update(&S, outlen_le, 4);
        blake2b_update(&S, in, inlen);
        blake2b_final(&S, out);
    } else {
        uint8_t v[64];
        blake2b_init(&S, 64);
        blake2b_update(&S, outlen_le, 4);
        blake2b_update(&S, in, inlen);
        blake2b_final(&S, v);
        memcpy(out, v, 32);
        out += 32;
        size_t to_produce = outlen - 32;
        while (to_produce > 64) {
            blake2b_init(&S, 64);
            blake2b_update(&S, v, 64);
            blake2b_final(&S, v);
            memcpy(out, v, 32);
            out += 32;
            to_produce -= 32;
        }
        blake2b_init(&S, to_produce);
        blake2b_update(&S, v, 64);
        blake2b_final(&S, out);
        secure_wipe(v, sizeof(v));
    }
}

/* ============================================================================
 * RFC 9106 Argon2id (v1.3) Core Block Permutation
 * ============================================================================ */
#define ARGON2_BLOCK_QWORDS 128
#define ARGON2_BLOCK_BYTES 1024
#define ARGON2_SYNC_POINTS 4
#define ARGON2_VERSION_13 0x13
#define ARGON2_TYPE_ID 2

typedef struct {
    uint64_t v[ARGON2_BLOCK_QWORDS];
} argon2_block;

static inline uint64_t fBlaMka(uint64_t x, uint64_t y) {
    const uint64_t m = 0xFFFFFFFFULL;
    const uint64_t xy = (x & m) * (y & m);
    return x + y + 2 * xy;
}

#define ARGON2_G(a, b, c, d) do { \
    a = fBlaMka(a, b); d = rotr64(d ^ a, 32); \
    c = fBlaMka(c, d); b = rotr64(b ^ c, 24); \
    a = fBlaMka(a, b); d = rotr64(d ^ a, 16); \
    c = fBlaMka(c, d); b = rotr64(b ^ c, 63); \
} while (0)

#define BLAKE2_ROUND_NOMSG(v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15) do { \
    ARGON2_G(v0, v4, v8,  v12); ARGON2_G(v1, v5, v9,  v13); \
    ARGON2_G(v2, v6, v10, v14); ARGON2_G(v3, v7, v11, v15); \
    ARGON2_G(v0, v5, v10, v15); ARGON2_G(v1, v6, v11, v12); \
    ARGON2_G(v2, v7, v8,  v13); ARGON2_G(v3, v4, v9,  v14); \
} while (0)

static void fill_block(
    const argon2_block *prev,
    const argon2_block *ref,
    argon2_block *next,
    int with_xor,
    argon2_block *blockR,
    argon2_block *block_tmp
) {
    for (int i = 0; i < ARGON2_BLOCK_QWORDS; ++i) {
        blockR->v[i] = ref->v[i] ^ prev->v[i];
        block_tmp->v[i] = blockR->v[i];
    }
    if (with_xor) {
        for (int i = 0; i < ARGON2_BLOCK_QWORDS; ++i) {
            block_tmp->v[i] ^= next->v[i];
        }
    }

    /* Row-wise permutation */
    for (int i = 0; i < 8; ++i) {
        BLAKE2_ROUND_NOMSG(
            blockR->v[16 * i + 0],  blockR->v[16 * i + 1],  blockR->v[16 * i + 2],  blockR->v[16 * i + 3],
            blockR->v[16 * i + 4],  blockR->v[16 * i + 5],  blockR->v[16 * i + 6],  blockR->v[16 * i + 7],
            blockR->v[16 * i + 8],  blockR->v[16 * i + 9],  blockR->v[16 * i + 10], blockR->v[16 * i + 11],
            blockR->v[16 * i + 12], blockR->v[16 * i + 13], blockR->v[16 * i + 14], blockR->v[16 * i + 15]
        );
    }
    /* Column-wise permutation */
    for (int i = 0; i < 8; ++i) {
        BLAKE2_ROUND_NOMSG(
            blockR->v[2 * i + 0],   blockR->v[2 * i + 1],   blockR->v[2 * i + 16],  blockR->v[2 * i + 17],
            blockR->v[2 * i + 32],  blockR->v[2 * i + 33],  blockR->v[2 * i + 48],  blockR->v[2 * i + 49],
            blockR->v[2 * i + 64],  blockR->v[2 * i + 65],  blockR->v[2 * i + 80],  blockR->v[2 * i + 81],
            blockR->v[2 * i + 96],  blockR->v[2 * i + 97],  blockR->v[2 * i + 112], blockR->v[2 * i + 113]
        );
    }

    for (int i = 0; i < ARGON2_BLOCK_QWORDS; ++i) {
        next->v[i] = block_tmp->v[i] ^ blockR->v[i];
    }
}

static void next_addresses(
    argon2_block *address_block,
    argon2_block *input_block,
    const argon2_block *zero_block,
    argon2_block *blockR,
    argon2_block *block_tmp
) {
    input_block->v[6]++;
    fill_block(zero_block, input_block, address_block, 0, blockR, block_tmp);
    fill_block(zero_block, address_block, address_block, 0, blockR, block_tmp);
}

typedef struct {
    argon2_block *memory;
    uint32_t memory_blocks;
    uint32_t lane_length;
    uint32_t segment_length;
    uint32_t passes;
    uint32_t lanes;
} argon2_instance;

typedef struct {
    const argon2_instance *inst;
    uint32_t pass;
    uint32_t lane;
    uint32_t slice;
} segment_job;

static uint32_t index_alpha(
    const argon2_instance *inst,
    uint32_t pass,
    uint32_t slice,
    uint32_t index,
    uint32_t pseudo_rand,
    int same_lane
) {
    uint32_t reference_area_size;
    uint64_t relative_position;
    uint32_t start_position = 0;

    if (pass == 0) {
        if (slice == 0) {
            reference_area_size = index - 1;
        } else if (same_lane) {
            reference_area_size = slice * inst->segment_length + index - 1;
        } else {
            reference_area_size = slice * inst->segment_length + ((index == 0) ? (uint32_t)-1 : 0);
        }
    } else {
        if (same_lane) {
            reference_area_size = inst->lane_length - inst->segment_length + index - 1;
        } else {
            reference_area_size = inst->lane_length - inst->segment_length + ((index == 0) ? (uint32_t)-1 : 0);
        }
        if (slice != ARGON2_SYNC_POINTS - 1) {
            start_position = (slice + 1) * inst->segment_length;
        }
    }

    relative_position = pseudo_rand;
    relative_position = (relative_position * relative_position) >> 32;
    relative_position = reference_area_size - 1 - ((reference_area_size * relative_position) >> 32);

    return (uint32_t)((start_position + relative_position) % inst->lane_length);
}

static void *fill_segment_worker(void *arg) {
    segment_job *job = (segment_job *)arg;
    const argon2_instance *inst = job->inst;
    uint32_t pass = job->pass;
    uint32_t lane = job->lane;
    uint32_t slice = job->slice;

    int data_independent = (pass == 0 && slice < ARGON2_SYNC_POINTS / 2);
    argon2_block zero_block, input_block, address_block, blockR, block_tmp;
    if (data_independent) {
        memset(&zero_block, 0, sizeof(zero_block));
        memset(&input_block, 0, sizeof(input_block));
        input_block.v[0] = pass;
        input_block.v[1] = lane;
        input_block.v[2] = slice;
        input_block.v[3] = inst->memory_blocks;
        input_block.v[4] = inst->passes;
        input_block.v[5] = ARGON2_TYPE_ID;
    }

    uint32_t starting_index = 0;
    if (pass == 0 && slice == 0) {
        starting_index = 2;
        if (data_independent) {
            next_addresses(&address_block, &input_block, &zero_block, &blockR, &block_tmp);
        }
    }

    uint32_t curr_offset = lane * inst->lane_length + slice * inst->segment_length + starting_index;
    uint32_t prev_offset = (curr_offset % inst->lane_length == 0)
        ? (curr_offset + inst->lane_length - 1)
        : (curr_offset - 1);

    for (uint32_t i = starting_index; i < inst->segment_length; ++i, ++curr_offset, ++prev_offset) {
        if (curr_offset % inst->lane_length == 1) {
            prev_offset = curr_offset - 1;
        }

        uint64_t pseudo_rand;
        if (data_independent) {
            if (i % ARGON2_BLOCK_QWORDS == 0) {
                next_addresses(&address_block, &input_block, &zero_block, &blockR, &block_tmp);
            }
            pseudo_rand = address_block.v[i % ARGON2_BLOCK_QWORDS];
        } else {
            pseudo_rand = inst->memory[prev_offset].v[0];
        }

        uint32_t ref_lane = (uint32_t)((pseudo_rand >> 32) % inst->lanes);
        if (pass == 0 && slice == 0) {
            ref_lane = lane;
        }
        uint32_t ref_index = index_alpha(
            inst, pass, slice, i, (uint32_t)(pseudo_rand & 0xFFFFFFFFULL), ref_lane == lane
        );

        const argon2_block *prev_block = &inst->memory[prev_offset];
        const argon2_block *ref_block = &inst->memory[ref_lane * inst->lane_length + ref_index];
        argon2_block *curr_block = &inst->memory[curr_offset];
        fill_block(prev_block, ref_block, curr_block, pass != 0, &blockR, &block_tmp);
    }

    if (data_independent) {
        secure_wipe(&address_block, sizeof(address_block));
        secure_wipe(&input_block, sizeof(input_block));
    }
    secure_wipe(&blockR, sizeof(blockR));
    secure_wipe(&block_tmp, sizeof(block_tmp));
    return NULL;
}

static int run_argon2id(
    const uint8_t *pwd, uint32_t pwdlen,
    const uint8_t *salt, uint32_t saltlen,
    const uint8_t *secret, uint32_t secretlen,
    uint32_t t_cost, uint32_t m_cost_kib, uint32_t parallelism,
    uint8_t *out, uint32_t outlen
) {
    if (!out || !salt || saltlen < 8 || outlen < 4 || outlen > 1024 ||
        t_cost < 1 || t_cost > ARGON2_MAX_TIME_COST ||
        parallelism < 1 || parallelism > 16 ||
        m_cost_kib < 8 * parallelism || m_cost_kib > ARGON2_MAX_MEMORY_KIB) {
        return -1;
    }

    uint32_t segment_length = m_cost_kib / (parallelism * ARGON2_SYNC_POINTS);
    if (segment_length < 2) segment_length = 2;
    uint32_t lane_length = segment_length * ARGON2_SYNC_POINTS;
    uint32_t memory_blocks = lane_length * parallelism;

    if (memory_blocks == 0 || (size_t)memory_blocks > SIZE_MAX / sizeof(argon2_block)) {
        return -1;
    }

    argon2_block *memory = (argon2_block *)calloc((size_t)memory_blocks, sizeof(argon2_block));
    if (!memory) {
        return -2;
    }

    /* H_0 */
    uint8_t h0[64];
    uint8_t le4[4];
    blake2b_state S;
    blake2b_init(&S, 64);
    store32_le(le4, parallelism); blake2b_update(&S, le4, 4);
    store32_le(le4, outlen);      blake2b_update(&S, le4, 4);
    store32_le(le4, m_cost_kib);  blake2b_update(&S, le4, 4);
    store32_le(le4, t_cost);      blake2b_update(&S, le4, 4);
    store32_le(le4, ARGON2_VERSION_13); blake2b_update(&S, le4, 4);
    store32_le(le4, ARGON2_TYPE_ID);    blake2b_update(&S, le4, 4);
    store32_le(le4, pwdlen);      blake2b_update(&S, le4, 4);
    if (pwdlen > 0 && pwd)        blake2b_update(&S, pwd, pwdlen);
    store32_le(le4, saltlen);     blake2b_update(&S, le4, 4);
    if (saltlen > 0 && salt)      blake2b_update(&S, salt, saltlen);
    store32_le(le4, secretlen);   blake2b_update(&S, le4, 4);
    if (secretlen > 0 && secret)  blake2b_update(&S, secret, secretlen);
    store32_le(le4, 0);           blake2b_update(&S, le4, 4); /* associated data = empty */
    blake2b_final(&S, h0);

    /* Fill first two blocks of every lane */
    uint8_t h0_ext[72];
    uint8_t raw_block[ARGON2_BLOCK_BYTES];
    memcpy(h0_ext, h0, 64);
    for (uint32_t l = 0; l < parallelism; ++l) {
        store32_le(h0_ext + 68, l);

        store32_le(h0_ext + 64, 0);
        blake2b_long(raw_block, ARGON2_BLOCK_BYTES, h0_ext, 72);
        for (int j = 0; j < ARGON2_BLOCK_QWORDS; ++j) {
            memory[l * lane_length + 0].v[j] = load64_le(raw_block + j * 8);
        }

        store32_le(h0_ext + 64, 1);
        blake2b_long(raw_block, ARGON2_BLOCK_BYTES, h0_ext, 72);
        for (int j = 0; j < ARGON2_BLOCK_QWORDS; ++j) {
            memory[l * lane_length + 1].v[j] = load64_le(raw_block + j * 8);
        }
    }
    secure_wipe(h0, sizeof(h0));
    secure_wipe(h0_ext, sizeof(h0_ext));
    secure_wipe(raw_block, sizeof(raw_block));

    argon2_instance inst;
    inst.memory = memory;
    inst.memory_blocks = memory_blocks;
    inst.lane_length = lane_length;
    inst.segment_length = segment_length;
    inst.passes = t_cost;
    inst.lanes = parallelism;

    pthread_t threads[16];
    segment_job jobs[16];

    for (uint32_t pass = 0; pass < t_cost; ++pass) {
        for (uint32_t slice = 0; slice < ARGON2_SYNC_POINTS; ++slice) {
            if (parallelism == 1) {
                jobs[0].inst = &inst;
                jobs[0].pass = pass;
                jobs[0].lane = 0;
                jobs[0].slice = slice;
                fill_segment_worker(&jobs[0]);
            } else {
                uint8_t started[16];
                memset(started, 0, sizeof(started));
                for (uint32_t l = 0; l < parallelism; ++l) {
                    jobs[l].inst = &inst;
                    jobs[l].pass = pass;
                    jobs[l].lane = l;
                    jobs[l].slice = slice;
                    if (pthread_create(&threads[l], NULL, fill_segment_worker, &jobs[l]) == 0) {
                        started[l] = 1;
                    } else {
                        fill_segment_worker(&jobs[l]);
                    }
                }
                for (uint32_t l = 0; l < parallelism; ++l) {
                    if (started[l]) {
                        pthread_join(threads[l], NULL);
                    }
                }
            }
        }
    }

    /* Finalize: XOR last block of every lane */
    argon2_block final_block = memory[lane_length - 1];
    for (uint32_t l = 1; l < parallelism; ++l) {
        const argon2_block *last = &memory[l * lane_length + (lane_length - 1)];
        for (int j = 0; j < ARGON2_BLOCK_QWORDS; ++j) {
            final_block.v[j] ^= last->v[j];
        }
    }
    for (int j = 0; j < ARGON2_BLOCK_QWORDS; ++j) {
        store64_le(raw_block + j * 8, final_block.v[j]);
    }
    blake2b_long(out, outlen, raw_block, ARGON2_BLOCK_BYTES);

    secure_wipe(&final_block, sizeof(final_block));
    secure_wipe(raw_block, sizeof(raw_block));
    secure_wipe(memory, (size_t)memory_blocks * sizeof(argon2_block));
    free(memory);
    return 0;
}

/* ============================================================================
 * JNI Entry Point: com.deniscerri.ytdl.vault.crypto.VaultArgon2.nativeArgon2id
 * ============================================================================ */
JNIEXPORT jbyteArray JNICALL
Java_com_deniscerri_ytdl_vault_crypto_VaultArgon2_nativeArgon2id(
    JNIEnv *env,
    jobject thiz,
    jbyteArray jPassword,
    jbyteArray jSalt,
    jbyteArray jSecret,
    jint iterations,
    jint memoryKiB,
    jint parallelism,
    jint outputBytes
) {
    (void)thiz;
    if (!jPassword || !jSalt || outputBytes < 4 || outputBytes > 1024 ||
        iterations <= 0 || iterations > (jint)ARGON2_MAX_TIME_COST ||
        memoryKiB <= 0 || memoryKiB > (jint)ARGON2_MAX_MEMORY_KIB ||
        parallelism <= 0 || parallelism > 16) {
        return NULL;
    }

    jsize pwdLen = (*env)->GetArrayLength(env, jPassword);
    jsize saltLen = (*env)->GetArrayLength(env, jSalt);
    if (saltLen < 8) {
        return NULL;
    }
    jsize secLen = jSecret ? (*env)->GetArrayLength(env, jSecret) : 0;

    uint8_t *pwdBuf = pwdLen > 0 ? (uint8_t *)malloc((size_t)pwdLen) : NULL;
    uint8_t *saltBuf = saltLen > 0 ? (uint8_t *)malloc((size_t)saltLen) : NULL;
    uint8_t *secBuf = secLen > 0 ? (uint8_t *)malloc((size_t)secLen) : NULL;
    uint8_t *outBuf = (uint8_t *)malloc((size_t)outputBytes);

    if (!outBuf || (pwdLen > 0 && !pwdBuf) || (saltLen > 0 && !saltBuf) || (secLen > 0 && !secBuf)) {
        free(pwdBuf);
        free(saltBuf);
        free(secBuf);
        free(outBuf);
        return NULL;
    }

    if (pwdLen > 0) (*env)->GetByteArrayRegion(env, jPassword, 0, pwdLen, (jbyte *)pwdBuf);
    if (saltLen > 0) (*env)->GetByteArrayRegion(env, jSalt, 0, saltLen, (jbyte *)saltBuf);
    if (secLen > 0) (*env)->GetByteArrayRegion(env, jSecret, 0, secLen, (jbyte *)secBuf);

    int rc = run_argon2id(
        pwdBuf, (uint32_t)pwdLen,
        saltBuf, (uint32_t)saltLen,
        secBuf, (uint32_t)secLen,
        (uint32_t)iterations,
        (uint32_t)memoryKiB,
        (uint32_t)parallelism,
        outBuf, (uint32_t)outputBytes
    );

    jbyteArray result = NULL;
    if (rc == 0) {
        result = (*env)->NewByteArray(env, outputBytes);
        if (result) {
            (*env)->SetByteArrayRegion(env, result, 0, outputBytes, (const jbyte *)outBuf);
        }
    }

    secure_wipe(pwdBuf, (size_t)pwdLen);
    secure_wipe(saltBuf, (size_t)saltLen);
    secure_wipe(secBuf, (size_t)secLen);
    secure_wipe(outBuf, (size_t)outputBytes);
    free(pwdBuf);
    free(saltBuf);
    free(secBuf);
    free(outBuf);
    return result;
}
