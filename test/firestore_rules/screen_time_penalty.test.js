// The daily screen-time penalty, as `firestore.rules` sees it.
//
// `LeaderboardService.applyScreenTimePenalty` lowers `lifetimePoints` and the
// two period scores by at most 20, once per scoring day. That is the only way
// a score is ever allowed to fall — every other write is still bound by "may
// only grow" — so these cases pin both halves: the penalty must land, and the
// same shape of write without a fresh day marker must still be refused.
//
// The day marker is the whole mechanism. It is what makes a repeat a no-op
// client-side AND what the rule requires before it will accept a decrease, so
// the "same day twice" and "no marker" cases below are the ones that carry the
// security argument in `isScreenTimePenalty`.

const assert = require('node:assert/strict');
const { test } = require('node:test');

const {
  ALICE,
  CLOUDINARY_AVATAR,
  LIFETIME,
  MONTHLY,
  WEEKLY,
  assertFails,
  assertSucceeds,
  readDoc,
  seedDoc,
  withEnv,
} = require('./harness');

/** A lifetime doc already holding [lifetimePoints] and no prior penalty. */
const seededLifetime = (env, uid, lifetimePoints) =>
  seedDoc(env, LIFETIME, uid, {
    username: 'Alice',
    avatarEmoji: '👤',
    email: `${uid}@example.com`,
    profileImageUrl: CLOUDINARY_AVATAR,
    lifetimePoints,
    pointsBreakdown: { 'Wellbeing Activities': lifetimePoints },
  });

/** A period doc already holding [points]. */
const seededPeriod = (env, collection, uid, points) =>
  seedDoc(env, collection, uid, {
    username: 'Alice',
    avatarEmoji: '👤',
    profileImageUrl: CLOUDINARY_AVATAR,
    points,
  });

/** The exact write `applyScreenTimePenalty` makes on the lifetime doc. */
const lifetimePenaltyPayload = ({ from, drop, day }) => ({
  lifetimePoints: from - drop,
  pointsBreakdown: { 'Excess Screen Time': -drop },
  lastScreenTimePenaltyDay: day,
});

/** The exact write it makes on a period doc. */
const periodPenaltyPayload = ({ from, drop, day }) => ({
  points: from - drop,
  lastScreenTimePenaltyDay: day,
});

// ---------------------------------------------------------------------------
// The penalty lands
// ---------------------------------------------------------------------------

test('the penalty may lower the lifetime total by 20', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();

    await assertSucceeds(
      alice.collection(LIFETIME).doc(ALICE).set(
        lifetimePenaltyPayload({ from: 100, drop: 20, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    const stored = await readDoc(env, LIFETIME, ALICE);
    assert.equal(stored.lifetimePoints, 80);
    assert.equal(stored.lastScreenTimePenaltyDay, '2026-03-09');
  });
});

for (const collection of [WEEKLY, MONTHLY]) {
  test(`${collection}: the penalty may lower the score by 20`, async () => {
    await withEnv(async (env) => {
      await seededPeriod(env, collection, ALICE, 60);
      const alice = env.authenticatedContext(ALICE).firestore();

      await assertSucceeds(
        alice.collection(collection).doc(ALICE).set(
          periodPenaltyPayload({ from: 60, drop: 20, day: '2026-03-09' }),
          { merge: true },
        ),
      );

      const stored = await readDoc(env, collection, ALICE);
      assert.equal(stored.points, 40);
    });
  });
}

// ---------------------------------------------------------------------------
// The bound still holds
// ---------------------------------------------------------------------------

test('a penalty may not take more than 20 in one write', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();

    // 21 is one past the app's own constant. Refusing it is what stops the
    // penalty branch becoming a general-purpose "drain my score" hole.
    await assertFails(
      alice.collection(LIFETIME).doc(ALICE).set(
        lifetimePenaltyPayload({ from: 100, drop: 21, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 100);
  });
});

test('the same day cannot be deducted twice', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();
    const doc = () => alice.collection(LIFETIME).doc(ALICE);

    await assertSucceeds(
      doc().set(
        lifetimePenaltyPayload({ from: 100, drop: 20, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    // Re-sending the identical day marker must be refused: the rule requires
    // the marker to *change*. This is the backstop behind the client's own
    // prefs check — it is what protects a second device on the same day.
    await assertFails(
      doc().set(
        lifetimePenaltyPayload({ from: 80, drop: 20, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 80);
  });
});

test('a decrease with no day marker is still refused', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();

    // The original anti-cheat guarantee: a bare "set my total lower" write
    // must remain impossible, exactly as before this feature existed.
    await assertFails(
      alice
        .collection(LIFETIME)
        .doc(ALICE)
        .set({ lifetimePoints: 80 }, { merge: true }),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 100);
  });
});

test('a malformed day marker is refused', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();

    // A free-form string would let a client invent unlimited distinct "days"
    // without even pretending to be a date; the pattern keeps the key honest.
    await assertFails(
      alice.collection(LIFETIME).doc(ALICE).set(
        {
          lifetimePoints: 80,
          lastScreenTimePenaltyDay: 'yesterday',
        },
        { merge: true },
      ),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 100);
  });
});

test('the penalty cannot raise a score', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();

    // "Decrease" is asserted as `new <= old`, so this must fail on the
    // increase bound (101 over) rather than by accident.
    await assertFails(
      alice.collection(LIFETIME).doc(ALICE).set(
        {
          lifetimePoints: 300,
          lastScreenTimePenaltyDay: '2026-03-09',
        },
        { merge: true },
      ),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 100);
  });
});

test('one user cannot apply a penalty to another user', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const bob = env.authenticatedContext('bob').firestore();

    // Sabotage path: draining someone else's score. The uid check is what
    // stops it, and it must hold for the penalty write like any other.
    await assertFails(
      bob.collection(LIFETIME).doc(ALICE).set(
        lifetimePenaltyPayload({ from: 100, drop: 20, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    assert.equal((await readDoc(env, LIFETIME, ALICE)).lifetimePoints, 100);
  });
});
// ---------------------------------------------------------------------------
// The marker is monotonic (regression)
// ---------------------------------------------------------------------------

test('an older day cannot be charged after a newer one has settled', async () => {
  await withEnv(async (env) => {
    await seededLifetime(env, ALICE, 100);
    const alice = env.authenticatedContext(ALICE).firestore();
    const doc = () => alice.collection(LIFETIME).doc(ALICE);

    await assertSucceeds(
      doc().set(
        lifetimePenaltyPayload({ from: 100, drop: 20, day: '2026-03-09' }),
        { merge: true },
      ),
    );

    // A stale catch-up for the previous day. With only "the marker differs"
    // this succeeded — pulling the marker back to 03-08 and charging a second
    // 20 points for a day that had already been settled.
    await assertFails(
      doc().set(
        lifetimePenaltyPayload({ from: 80, drop: 20, day: '2026-03-08' }),
        { merge: true },
      ),
    );

    const stored = await readDoc(env, LIFETIME, ALICE);
    assert.equal(stored.lifetimePoints, 80);
    assert.equal(stored.lastScreenTimePenaltyDay, '2026-03-09');
  });
});
