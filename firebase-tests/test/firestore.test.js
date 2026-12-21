import assert from 'node:assert/strict';
import { assertFails, assertSucceeds } from '@firebase/rules-unit-testing';
import {
  FieldPath,
  Timestamp,
  arrayRemove,
  arrayUnion,
  collection,
  deleteDoc,
  deleteField,
  doc,
  getDoc,
  getDocs,
  increment,
  limit,
  limitToLast,
  orderBy,
  query,
  serverTimestamp,
  setDoc,
  updateDoc,
  where,
  writeBatch,
} from 'firebase/firestore';
import {
  anonDb,
  chatDb,
  cidOf,
  conversationWithMessage,
  createEnv,
  ensureConversation,
  googleDb,
  messageData,
  newConversationData,
  readAsAdmin,
  seed,
  send,
} from './helpers.js';

let env;

before(async () => {
  env = await createEnv({ firestore: true });
});

after(async () => {
  await env?.cleanup();
});

beforeEach(async () => {
  await env.clearFirestore();
});

const future = () => Timestamp.fromMillis(Date.now() + 24 * 3600 * 1000);

// =====================================================================================================
describe('users/{username}', () => {
  const profile = (username, extra = {}) => ({
    username,
    name: 'Alice A',
    avatar: 'https://example.com/a.jpg',
    lastActive: serverTimestamp(),
    ...extra,
  });

  it('owner upserts the profile with lastActive = serverTimestamp (set merge)', async () => {
    const db = chatDb(env, 'alice');
    await assertSucceeds(setDoc(doc(db, 'users/alice'), profile('alice'), { merge: true }));
    // second upsert (update path)
    await assertSucceeds(setDoc(doc(db, 'users/alice'), profile('alice', { name: '' , avatar: '' }), { merge: true }));
  });

  it('presence heartbeat: update lastActive only', async () => {
    const db = chatDb(env, 'alice');
    await assertSucceeds(setDoc(doc(db, 'users/alice'), profile('alice')));
    await assertSucceeds(updateDoc(doc(db, 'users/alice'), { lastActive: serverTimestamp() }));
    await assertSucceeds(setDoc(doc(db, 'users/alice'), { lastActive: serverTimestamp() }, { merge: true }));
  });

  it('profile fields may be empty strings or null; lastActive may be omitted', async () => {
    const db = chatDb(env, 'alice');
    await assertSucceeds(setDoc(doc(db, 'users/alice'), { username: 'alice', name: '', avatar: '' }));
    await assertSucceeds(setDoc(doc(db, 'users/alice'), { username: 'alice', name: null, avatar: null }, { merge: true }));
  });

  it('anyone signed in reads profiles; unauthenticated cannot', async () => {
    await seed(env, (db) => setDoc(doc(db, 'users/alice'), { username: 'alice', name: 'A', avatar: '' }));
    await assertSucceeds(getDoc(doc(chatDb(env, 'bob'), 'users/alice')));
    await assertSucceeds(getDoc(doc(googleDb(env, 'firebaseUid123'), 'users/alice')));
    await assertFails(getDoc(doc(anonDb(env), 'users/alice')));
  });

  it("denies writing another user's profile", async () => {
    const db = chatDb(env, 'mallory');
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice'), { merge: true }));
    await seed(env, (a) => setDoc(doc(a, 'users/alice'), { username: 'alice', name: 'A', avatar: '' }));
    await assertFails(updateDoc(doc(db, 'users/alice'), { lastActive: serverTimestamp() }));
    await assertFails(updateDoc(doc(db, 'users/alice'), { name: 'hacked' }));
  });

  it('denies a forged lastActive (client time)', async () => {
    const db = chatDb(env, 'alice');
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice', { lastActive: future() })));
    await assertSucceeds(setDoc(doc(db, 'users/alice'), profile('alice')));
    await assertFails(updateDoc(doc(db, 'users/alice'), { lastActive: future() }));
    await assertFails(updateDoc(doc(db, 'users/alice'), { lastActive: Timestamp.now() }));
  });

  it('denies username != doc id, extra fields, bad types, deletes', async () => {
    const db = chatDb(env, 'alice');
    await assertFails(setDoc(doc(db, 'users/alice'), profile('bob')));
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice', { isAdmin: true })));
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice', { name: 42 })));
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice', { avatar: 'x'.repeat(2049) })));
    await assertSucceeds(setDoc(doc(db, 'users/alice'), profile('alice')));
    await assertFails(updateDoc(doc(db, 'users/alice'), { username: 'bob' }));
    await assertFails(deleteDoc(doc(db, 'users/alice')));
  });

  it('denies profile writes from a non-chat (Google/phone) session even with a matching uid', async () => {
    const db = googleDb(env, 'alice');
    await assertFails(setDoc(doc(db, 'users/alice'), profile('alice')));
  });

  describe('private/devices', () => {
    it('owner registers and removes FCM tokens with arrayUnion / arrayRemove', async () => {
      const db = chatDb(env, 'alice');
      const ref = doc(db, 'users/alice/private/devices');
      await assertSucceeds(setDoc(ref, { tokens: arrayUnion('token-1') }, { merge: true })); // create
      await assertSucceeds(setDoc(ref, { tokens: arrayUnion('token-2') }, { merge: true }));
      await assertSucceeds(updateDoc(ref, { tokens: arrayUnion('token-1') }));
      await assertSucceeds(updateDoc(ref, { tokens: arrayRemove('token-1') }));
      await assertSucceeds(getDoc(ref));
      assert.deepEqual((await readAsAdmin(env, 'users/alice/private/devices')).tokens, ['token-2']);
    });

    it('ChatSession.registerPushToken: one batch adds the new token and drops the rotated one', async () => {
      const db = chatDb(env, 'alice');
      const ref = doc(db, 'users/alice/private/devices');
      // first registration on a fresh account: the batch creates the document
      let batch = writeBatch(db);
      batch.set(ref, { tokens: arrayUnion('old') }, { merge: true });
      await assertSucceeds(batch.commit());
      // token rotated: arrayUnion(new) + arrayRemove(previous) in the same batch
      batch = writeBatch(db);
      batch.set(ref, { tokens: arrayUnion('new') }, { merge: true });
      batch.update(ref, { tokens: arrayRemove('old') });
      await assertSucceeds(batch.commit());
      assert.deepEqual((await readAsAdmin(env, 'users/alice/private/devices')).tokens, ['new']);
    });

    it('ChatSession.signOut: set-merge arrayRemove works with or without the document; owner may delete it', async () => {
      const db = chatDb(env, 'alice');
      const ref = doc(db, 'users/alice/private/devices');
      await assertSucceeds(setDoc(ref, { tokens: arrayRemove('t') }, { merge: true })); // no document yet
      await assertSucceeds(setDoc(ref, { tokens: arrayUnion('t', 'u') }, { merge: true }));
      await assertSucceeds(setDoc(ref, { tokens: arrayRemove('t') }, { merge: true }));
      assert.deepEqual((await readAsAdmin(env, 'users/alice/private/devices')).tokens, ['u']);
      await assertFails(deleteDoc(doc(chatDb(env, 'bob'), 'users/alice/private/devices')));
      await assertFails(deleteDoc(doc(googleDb(env, 'alice'), 'users/alice/private/devices')));
      await assertSucceeds(deleteDoc(ref));
      assert.equal(await readAsAdmin(env, 'users/alice/private/devices'), undefined);
    });

    it("denies reading or writing someone else's devices", async () => {
      await seed(env, (a) => setDoc(doc(a, 'users/alice/private/devices'), { tokens: ['t'] }));
      const db = chatDb(env, 'bob');
      await assertFails(getDoc(doc(db, 'users/alice/private/devices')));
      await assertFails(updateDoc(doc(db, 'users/alice/private/devices'), { tokens: arrayUnion('evil') }));
      await assertFails(setDoc(doc(db, 'users/carol/private/devices'), { tokens: arrayUnion('evil') }));
      await assertFails(getDoc(doc(anonDb(env), 'users/alice/private/devices')));
    });

    it('denies extra fields, other private docs, non-list or oversized tokens, and non-chat sessions', async () => {
      const db = chatDb(env, 'alice');
      await assertFails(setDoc(doc(db, 'users/alice/private/devices'), { tokens: ['t'], extra: 1 }));
      await assertFails(setDoc(doc(db, 'users/alice/private/settings'), { tokens: ['t'] }));
      await assertFails(setDoc(doc(db, 'users/alice/private/devices'), { tokens: 't' }));
      await assertFails(setDoc(doc(db, 'users/alice/private/devices'),
        { tokens: Array.from({ length: 101 }, (_, i) => `t${i}`) }));
      await assertFails(setDoc(doc(googleDb(env, 'alice'), 'users/alice/private/devices'), { tokens: ['t'] }));
      await assertSucceeds(setDoc(doc(db, 'users/alice/private/devices'), { tokens: ['t'] }));
    });
  });
});

// =====================================================================================================
describe('conversations/{cid}: create', () => {
  it('ensureConversation (transaction get → set) creates alice__bob', async () => {
    const db = chatDb(env, 'bob');
    const cid = await assertSucceeds(ensureConversation(db, 'bob', 'alice'));
    assert.equal(cid, 'alice__bob');
    const data = await readAsAdmin(env, 'conversations/alice__bob');
    assert.deepEqual(data.usernames, ['alice', 'bob']);
    // second call is a no-op
    await assertSucceeds(ensureConversation(chatDb(env, 'alice'), 'alice', 'bob'));
  });

  it('plain set without updatedAt / lastMessage is also a valid create', async () => {
    const db = chatDb(env, 'alice');
    const { updatedAt, lastMessage, ...rest } = newConversationData('alice', 'bob');
    await assertSucceeds(setDoc(doc(db, 'conversations/alice__bob'), rest));
  });

  it('a party can read a conversation that does not exist yet; others cannot', async () => {
    await assertSucceeds(getDoc(doc(chatDb(env, 'alice'), 'conversations/alice__bob')));
    await assertSucceeds(getDoc(doc(chatDb(env, 'bob'), 'conversations/alice__bob')));
    await assertFails(getDoc(doc(chatDb(env, 'carol'), 'conversations/alice__bob')));
    await assertFails(getDoc(doc(chatDb(env, 'ali'), 'conversations/alice__bob')));
    await assertFails(getDoc(doc(anonDb(env), 'conversations/alice__bob')));
  });

  it('denies a non-member creating a conversation', async () => {
    const db = chatDb(env, 'carol');
    await assertFails(setDoc(doc(db, 'conversations/alice__bob'), newConversationData('alice', 'bob')));
  });

  it('denies unsorted usernames, a mismatched id and self-chat', async () => {
    const db = chatDb(env, 'alice');
    await assertFails(setDoc(doc(db, 'conversations/bob__alice'), { ...newConversationData('alice', 'bob'), usernames: ['bob', 'alice'] }));
    await assertFails(setDoc(doc(db, 'conversations/alice__bob'), { ...newConversationData('alice', 'bob'), usernames: ['bob', 'alice'] }));
    await assertFails(setDoc(doc(db, 'conversations/alice_bob'), newConversationData('alice', 'bob')));
    await assertFails(setDoc(doc(db, 'conversations/alice__bobby'), newConversationData('alice', 'bob')));
    await assertFails(setDoc(doc(db, 'conversations/alice__alice'), { ...newConversationData('alice', 'alice'), usernames: ['alice', 'alice'] }));
    await assertFails(setDoc(doc(db, 'conversations/alice__bob__carol'), { ...newConversationData('alice', 'bob'), usernames: ['alice', 'bob', 'carol'] }));
    // a third member smuggled in behind a valid id
    await assertFails(setDoc(doc(db, 'conversations/alice__bob'), { ...newConversationData('alice', 'bob'), usernames: ['alice', 'bob', 'carol'] }));
    await assertFails(setDoc(doc(db, 'conversations/alice'), { ...newConversationData('alice', 'bob'), usernames: ['alice'] }));
  });

  it('denies non-empty maps, missing maps, a lastMessage, extra fields and client timestamps', async () => {
    const db = chatDb(env, 'alice');
    const ref = doc(db, 'conversations/alice__bob');
    const base = newConversationData('alice', 'bob');
    await assertFails(setDoc(ref, { ...base, unread: { bob: 5 } }));
    await assertFails(setDoc(ref, { ...base, muted: { bob: true } }));
    await assertFails(setDoc(ref, { ...base, lastRead: { bob: serverTimestamp() } }));
    const { typing, ...missingTyping } = base;
    await assertFails(setDoc(ref, missingTyping));
    await assertFails(setDoc(ref, { ...base, lastMessage: { id: 'x', sender: 'alice', type: 'text', preview: 'hi', createdAt: serverTimestamp() } }));
    await assertFails(setDoc(ref, { ...base, admin: 'alice' }));
    await assertFails(setDoc(ref, { ...base, createdAt: Timestamp.now() }));
    await assertFails(setDoc(ref, { ...base, updatedAt: future() }));
  });

  it('denies a non-chat (Google/phone) session', async () => {
    const db = googleDb(env, 'alice');
    await assertFails(setDoc(doc(db, 'conversations/alice__bob'), newConversationData('alice', 'bob')));
  });

  it('a blind set over an existing conversation (reset) is denied — use a transaction', async () => {
    await ensureConversation(chatDb(env, 'alice'), 'alice', 'bob');
    await assertFails(setDoc(doc(chatDb(env, 'bob'), 'conversations/alice__bob'), newConversationData('alice', 'bob')));
  });
});

// =====================================================================================================
describe('conversations: read + inbox query', () => {
  it('members read the conversation; non-members and anonymous cannot', async () => {
    const { cid } = await conversationWithMessage(env);
    await assertSucceeds(getDoc(doc(chatDb(env, 'alice'), 'conversations', cid)));
    await assertSucceeds(getDoc(doc(chatDb(env, 'bob'), 'conversations', cid)));
    await assertFails(getDoc(doc(chatDb(env, 'carol'), 'conversations', cid)));
    await assertFails(getDoc(doc(anonDb(env), 'conversations', cid)));
    await assertFails(getDoc(doc(googleDb(env, 'alice'), 'conversations', cid)));
  });

  it('inbox query (array-contains me, orderBy updatedAt desc, limit 100) is allowed', async () => {
    await conversationWithMessage(env, 'alice', 'bob');
    await conversationWithMessage(env, 'carol', 'alice');
    await conversationWithMessage(env, 'bob', 'carol');
    const db = chatDb(env, 'alice');
    const q = query(collection(db, 'conversations'), where('usernames', 'array-contains', 'alice'),
      orderBy('updatedAt', 'desc'), limit(100));
    const snap = await assertSucceeds(getDocs(q));
    assert.deepEqual(snap.docs.map((d) => d.id).sort(), ['alice__bob', 'alice__carol']);
  });

  it('inbox query of a user without conversations is allowed (empty)', async () => {
    const snap = await assertSucceeds(getDocs(query(collection(chatDb(env, 'dave'), 'conversations'),
      where('usernames', 'array-contains', 'dave'), orderBy('updatedAt', 'desc'), limit(100))));
    assert.equal(snap.size, 0);
  });

  it('denies listing without the membership filter or for another user', async () => {
    await conversationWithMessage(env);
    const db = chatDb(env, 'alice');
    await assertFails(getDocs(collection(db, 'conversations')));
    await assertFails(getDocs(query(collection(db, 'conversations'), orderBy('updatedAt', 'desc'))));
    await assertFails(getDocs(query(collection(db, 'conversations'), where('usernames', 'array-contains', 'bob'))));
    await assertFails(getDocs(query(collection(db, 'conversations'), where('usernames', 'array-contains-any', ['alice', 'bob']))));
    await assertFails(getDocs(query(collection(anonDb(env), 'conversations'), where('usernames', 'array-contains', 'alice'))));
  });
});

// =====================================================================================================
describe('send (WriteBatch: message set + conversation update)', () => {
  it('first message right after the conversation create, then replies; counters and preview', async () => {
    const alice = chatDb(env, 'alice');
    const bob = chatDb(env, 'bob');
    const cid = await assertSucceeds(ensureConversation(alice, 'alice', 'bob'));
    const m1 = await assertSucceeds(send(alice, 'alice', 'bob', { type: 'text', text: '  hey there  ' }));
    let c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.unread.bob, 1);
    assert.equal(c.unread.alice, 0);
    assert.equal(c.lastMessage.id, m1);
    assert.equal(c.lastMessage.preview, 'hey there');
    assert.ok(c.lastRead.alice);

    await assertSucceeds(send(alice, 'alice', 'bob', { type: 'like' }));
    c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.unread.bob, 2);

    await assertSucceeds(send(bob, 'bob', 'alice', { type: 'text', text: 'yo' }));
    c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.unread.alice, 1);
    assert.equal(c.unread.bob, 0);
    assert.equal(c.lastMessage.sender, 'bob');
  });

  it('all message types: image, artwork (shared post), like, reply', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    const m1 = await assertSucceeds(send(alice, 'alice', 'bob', {
      type: 'image', text: '',
      imageUrl: 'https://firebasestorage.googleapis.com/v0/b/x/o/chat%2Falice__bob%2Falice%2Fa.jpg?alt=media&token=t',
      imageWidth: 1200, imageHeight: 1600,
    }));
    await assertSucceeds(send(alice, 'alice', 'bob', {
      type: 'artwork', text: '',
      artwork: { id: 'art-1', title: 'Starry Night', imageUrl: 'https://example.com/s.jpg', artistName: 'Vincent' },
    }));
    await assertSucceeds(send(alice, 'alice', 'bob', {
      type: 'artwork', text: '', artwork: { id: 'art-2', title: null, imageUrl: null, artistName: null },
    }));
    await assertSucceeds(send(chatDb(env, 'bob'), 'bob', 'alice', {
      type: 'text', text: 'nice',
      replyTo: { id: m1, sender: 'alice', type: 'image', preview: 'Sent a photo' },
    }));
    await assertSucceeds(send(alice, 'alice', 'bob', { type: 'like', text: '' }));
    // image caption
    await assertSucceeds(send(alice, 'alice', 'bob', { type: 'image', text: 'look', imageUrl: 'https://e.com/p.jpg' }));
    // replyTo may carry the quoted message's createdAt
    await assertSucceeds(send(alice, 'alice', 'bob', {
      text: 'ok', replyTo: { id: m1, sender: 'alice', type: 'image', preview: 'Sent a photo', createdAt: Timestamp.now() },
    }));
    // null optional fields may be omitted entirely
    const minimal = doc(collection(alice, 'conversations/alice__bob/messages'));
    await assertSucceeds(setDoc(minimal, { sender: 'alice', type: 'like', reactions: {}, createdAt: serverTimestamp(), unsent: false }));
  });

  it('denies an oversized lastMessage preview', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    await assertFails(send(alice, 'alice', 'bob', { text: 'hello' }, { lastMessage: { preview: 'p'.repeat(201) } }));
    await assertSucceeds(send(alice, 'alice', 'bob', { text: 'hello' }, { lastMessage: { preview: 'p'.repeat(200) } }));
  });

  it('text of exactly 4000 characters (incl. multi-byte) is allowed; 4001 is denied', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    await assertSucceeds(send(alice, 'alice', 'bob', { text: 'a'.repeat(4000) }));
    await assertSucceeds(send(alice, 'alice', 'bob', { text: 'अ'.repeat(4000) }));
    await assertFails(send(alice, 'alice', 'bob', { text: 'a'.repeat(4001) }));
  });

  it('create conversation + first message in the same batch also works (getAfter)', async () => {
    const alice = chatDb(env, 'alice');
    const convRef = doc(alice, 'conversations/alice__bob');
    const msgRef = doc(collection(convRef, 'messages'));
    const batch = writeBatch(alice);
    batch.set(convRef, newConversationData('alice', 'bob'));
    batch.set(msgRef, messageData('alice'));
    await assertSucceeds(batch.commit());
  });

  it('usernames containing dots work with FieldPath map keys', async () => {
    const a = chatDb(env, 'john.doe');
    const cid = await assertSucceeds(ensureConversation(a, 'john.doe', 'mary_k'));
    assert.equal(cid, 'john.doe__mary_k');
    await assertSucceeds(send(a, 'john.doe', 'mary_k', { text: 'hi' }));
    await assertSucceeds(send(chatDb(env, 'mary_k'), 'mary_k', 'john.doe', { text: 'hey' }));
    const c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.unread['john.doe'], 1);
  });

  it('denies sender spoofing (message.sender or lastMessage.sender)', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    await assertFails(send(alice, 'alice', 'bob', {}, { message: { sender: 'bob' }, lastMessage: { sender: 'bob' } }));
    await assertFails(send(alice, 'alice', 'bob', {}, { lastMessage: { sender: 'bob' } }));
    // a lone message create claiming to be bob
    await assertFails(setDoc(doc(alice, 'conversations/alice__bob/messages/m1'), messageData('bob')));
  });

  it('denies a non-member posting into a conversation', async () => {
    await ensureConversation(chatDb(env, 'alice'), 'alice', 'bob');
    const carol = chatDb(env, 'carol');
    await assertFails(setDoc(doc(carol, 'conversations/alice__bob/messages/m1'), messageData('carol')));
    // full send batch into alice__bob
    const convRef = doc(carol, 'conversations/alice__bob');
    const msgRef = doc(collection(convRef, 'messages'));
    const batch = writeBatch(carol);
    batch.set(msgRef, messageData('carol'));
    batch.update(convRef,
      new FieldPath('lastMessage'), { id: msgRef.id, sender: 'carol', type: 'text', preview: 'hi', createdAt: serverTimestamp() },
      new FieldPath('updatedAt'), serverTimestamp(),
      new FieldPath('unread', 'bob'), increment(1));
    await assertFails(batch.commit());
  });

  it('denies a message in a conversation that does not exist', async () => {
    const alice = chatDb(env, 'alice');
    await assertFails(setDoc(doc(alice, 'conversations/alice__bob/messages/m1'), messageData('alice')));
  });

  it('denies client createdAt, unsent/reactions on create, bad type, extra fields, bad content', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    const ref = doc(alice, 'conversations/alice__bob/messages/m1');
    await assertFails(setDoc(ref, { ...messageData('alice'), createdAt: Timestamp.now() }));
    await assertFails(setDoc(ref, { ...messageData('alice'), createdAt: future() }));
    await assertFails(setDoc(ref, { ...messageData('alice'), unsent: true }));
    await assertFails(setDoc(ref, { ...messageData('alice'), reactions: { bob: '❤️' } }));
    await assertFails(setDoc(ref, { ...messageData('alice'), type: 'video' }));
    await assertFails(setDoc(ref, { ...messageData('alice'), type: 'unsent' }));
    await assertFails(setDoc(ref, { ...messageData('alice'), edited: true }));
    await assertFails(setDoc(ref, { ...messageData('alice'), text: '' })); // empty text message
    await assertFails(setDoc(ref, messageData('alice', { type: 'image', text: '', imageUrl: null })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'artwork', text: '', artwork: null })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'artwork', artwork: { id: 'a', price: 5 } })));
    await assertFails(setDoc(ref, messageData('alice', { replyTo: { id: 'x', sender: 'bob', type: 'text', preview: 'p', extra: 1 } })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'image', imageUrl: 'u', imageWidth: 'wide' })));
    const { unsent, ...noUnsent } = messageData('alice');
    await assertFails(setDoc(ref, noUnsent));
    // the valid baseline passes
    await assertSucceeds(setDoc(ref, messageData('alice')));
  });

  it('denies a lastMessage that points to no message / a peer message / mismatching type', async () => {
    const { cid } = await conversationWithMessage(env);
    const bobMsg = await send(chatDb(env, 'bob'), 'bob', 'alice', { text: 'hello' });
    const alice = chatDb(env, 'alice');
    const convRef = doc(alice, 'conversations', cid);
    const lm = (id, type = 'text') => ({ id, sender: 'alice', type, preview: 'fake', createdAt: serverTimestamp() });
    await assertFails(updateDoc(convRef, { lastMessage: lm('does-not-exist'), updatedAt: serverTimestamp() }));
    await assertFails(updateDoc(convRef, { lastMessage: lm(bobMsg), updatedAt: serverTimestamp() }));
    await assertFails(send(alice, 'alice', 'bob', { type: 'text', text: 'x' }, { lastMessage: { type: 'like' } }));
    await assertFails(send(alice, 'alice', 'bob', { type: 'text', text: 'x' }, { lastMessage: { createdAt: Timestamp.now() } }));
    await assertFails(send(alice, 'alice', 'bob', {}, { lastMessage: { admin: true } }));
    await assertFails(updateDoc(convRef, { lastMessage: null }));
  });

  it('denies tampering with unread counters', async () => {
    const { cid } = await conversationWithMessage(env); // unread.bob == 1
    const alice = chatDb(env, 'alice');
    const convRef = doc(alice, 'conversations', cid);
    await assertFails(updateDoc(convRef, new FieldPath('unread', 'bob'), 99));
    await assertFails(updateDoc(convRef, new FieldPath('unread', 'bob'), 0));
    await assertFails(updateDoc(convRef, new FieldPath('unread', 'bob'), increment(1))); // without a send
    await assertFails(updateDoc(convRef, new FieldPath('unread', 'alice'), 3));
    await assertFails(updateDoc(convRef, new FieldPath('unread', 'carol'), 1));
    // a send that adds more than one unread
    await assertFails(send(alice, 'alice', 'bob', {}, { unreadIncrement: 2 }));
    await assertFails(send(alice, 'alice', 'bob', {}, { unreadIncrement: -1 }));
    // a send that also clears the peer's lastRead or touches a third user's key
    await assertFails(send(alice, 'alice', 'bob', {}, { extraConversationFields: [new FieldPath('lastRead', 'bob'), serverTimestamp()] }));
    await assertFails(send(alice, 'alice', 'bob', {}, { extraConversationFields: [new FieldPath('unread', 'carol'), 1] }));
    await assertFails(send(alice, 'alice', 'bob', {}, { extraConversationFields: [new FieldPath('muted', 'bob'), true] }));
    // the same send without tampering passes
    await assertSucceeds(send(alice, 'alice', 'bob', {}));
    assert.equal((await readAsAdmin(env, `conversations/${cid}`)).unread.bob, 2);
  });

  it('denies changing usernames or createdAt, bumping updatedAt without a send, and deleting', async () => {
    const { cid } = await conversationWithMessage(env);
    const alice = chatDb(env, 'alice');
    const convRef = doc(alice, 'conversations', cid);
    await assertFails(updateDoc(convRef, { usernames: ['alice', 'mallory'] }));
    await assertFails(updateDoc(convRef, { usernames: arrayUnion('carol') }));
    await assertFails(updateDoc(convRef, { createdAt: serverTimestamp() }));
    await assertFails(updateDoc(convRef, { updatedAt: serverTimestamp() }));
    await assertFails(updateDoc(convRef, { pinned: true }));
    await assertFails(deleteDoc(convRef));
    await assertFails(deleteDoc(doc(chatDb(env, 'bob'), 'conversations', cid)));
  });

  it('denies non-members updating the conversation', async () => {
    const { cid } = await conversationWithMessage(env);
    const carol = chatDb(env, 'carol');
    const convRef = doc(carol, 'conversations', cid);
    await assertFails(updateDoc(convRef, new FieldPath('muted', 'carol'), true));
    await assertFails(updateDoc(convRef, new FieldPath('typing', 'carol'), serverTimestamp()));
  });
});

// =====================================================================================================
describe('per-user conversation state', () => {
  it('mark read: unread.me = 0, lastRead.me = serverTimestamp, markedUnread.me deleted', async () => {
    const { cid } = await conversationWithMessage(env);
    const bob = chatDb(env, 'bob');
    const ref = doc(bob, 'conversations', cid);
    await assertSucceeds(updateDoc(ref,
      new FieldPath('markedUnread', 'bob'), true));
    await assertSucceeds(updateDoc(ref,
      new FieldPath('unread', 'bob'), 0,
      new FieldPath('lastRead', 'bob'), serverTimestamp(),
      new FieldPath('markedUnread', 'bob'), deleteField()));
    const c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.unread.bob, 0);
    assert.ok(c.lastRead.bob);
    assert.equal(c.markedUnread.bob, undefined);
  });

  it("denies changing the other user's lastRead / forged read time", async () => {
    const { cid } = await conversationWithMessage(env);
    const alice = chatDb(env, 'alice');
    const ref = doc(alice, 'conversations', cid);
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'bob'), serverTimestamp()));
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'alice'), future()));
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'alice'), deleteField()));
    await assertFails(updateDoc(ref, new FieldPath('unread', 'bob'), 0)); // clearing bob's badge
    // once bob has read: deleting his receipt or replacing the whole map (dropping it) is denied
    await updateDoc(doc(chatDb(env, 'bob'), 'conversations', cid), new FieldPath('lastRead', 'bob'), serverTimestamp());
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'bob'), deleteField()));
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'bob'), Timestamp.fromMillis(0)));
    await assertFails(updateDoc(ref, { lastRead: { alice: serverTimestamp() } }));
    await assertSucceeds(updateDoc(ref, new FieldPath('lastRead', 'alice'), serverTimestamp()));
  });

  it('typing: set with serverTimestamp and delete; nothing else', async () => {
    const { cid } = await conversationWithMessage(env);
    const bob = chatDb(env, 'bob');
    const ref = doc(bob, 'conversations', cid);
    await assertSucceeds(updateDoc(ref, new FieldPath('typing', 'bob'), serverTimestamp()));
    await assertSucceeds(updateDoc(ref, new FieldPath('typing', 'bob'), deleteField()));
    await assertFails(updateDoc(ref, new FieldPath('typing', 'bob'), future()));
    await assertFails(updateDoc(ref, new FieldPath('typing', 'alice'), serverTimestamp()));
    await assertSucceeds(updateDoc(doc(chatDb(env, 'alice'), 'conversations', cid), new FieldPath('typing', 'alice'), serverTimestamp()));
    await assertFails(updateDoc(ref, new FieldPath('typing', 'alice'), deleteField()));
    await assertFails(updateDoc(ref, { typing: {} }));
  });

  it('mute / mark unread / delete chat (clearedAt) for me', async () => {
    const { cid } = await conversationWithMessage(env);
    const bob = chatDb(env, 'bob');
    const ref = doc(bob, 'conversations', cid);
    await assertSucceeds(updateDoc(ref, new FieldPath('muted', 'bob'), true));
    await assertSucceeds(updateDoc(ref, new FieldPath('muted', 'bob'), false));
    await assertSucceeds(updateDoc(ref, new FieldPath('markedUnread', 'bob'), true));
    await assertSucceeds(updateDoc(ref, new FieldPath('markedUnread', 'bob'), false));
    await assertSucceeds(updateDoc(ref, new FieldPath('clearedAt', 'bob'), serverTimestamp()));
    await assertSucceeds(updateDoc(ref,
      new FieldPath('clearedAt', 'bob'), serverTimestamp(),
      new FieldPath('unread', 'bob'), 0,
      new FieldPath('markedUnread', 'bob'), deleteField()));
  });

  it("denies changing the other user's muted / markedUnread / clearedAt, or bad values", async () => {
    const { cid } = await conversationWithMessage(env);
    const bob = chatDb(env, 'bob');
    const ref = doc(bob, 'conversations', cid);
    await assertFails(updateDoc(ref, new FieldPath('muted', 'alice'), true));
    await assertFails(updateDoc(ref, new FieldPath('markedUnread', 'alice'), true));
    await assertFails(updateDoc(ref, new FieldPath('clearedAt', 'alice'), serverTimestamp()));
    await assertFails(updateDoc(ref, new FieldPath('muted', 'bob'), 'yes'));
    await assertFails(updateDoc(ref, new FieldPath('clearedAt', 'bob'), 'now'));
    await assertFails(updateDoc(ref, { muted: { alice: false, bob: true } }));
    // the caller's own key plus the other user's key in one write
    await assertFails(updateDoc(ref, new FieldPath('clearedAt', 'bob'), serverTimestamp(), new FieldPath('clearedAt', 'alice'), serverTimestamp()));
    await assertFails(updateDoc(ref, new FieldPath('muted', 'bob'), true, new FieldPath('muted', 'alice'), true));
    await assertFails(updateDoc(ref, new FieldPath('markedUnread', 'bob'), true, new FieldPath('markedUnread', 'alice'), true));
    await assertFails(updateDoc(ref, new FieldPath('lastRead', 'bob'), serverTimestamp(), new FieldPath('lastRead', 'alice'), serverTimestamp()));
    await assertFails(updateDoc(ref, new FieldPath('typing', 'bob'), serverTimestamp(), new FieldPath('typing', 'alice'), serverTimestamp()));
    // each of them alone is fine
    await assertSucceeds(updateDoc(ref, new FieldPath('clearedAt', 'bob'), serverTimestamp()));
  });
});

// =====================================================================================================
describe('messages: read', () => {
  it('members read the thread query (orderBy createdAt, createdAt > clearedAt, limitToLast)', async () => {
    const { cid } = await conversationWithMessage(env);
    await send(chatDb(env, 'bob'), 'bob', 'alice', { text: 'reply' });
    for (const who of ['alice', 'bob']) {
      const db = chatDb(env, who);
      const q = query(collection(db, 'conversations', cid, 'messages'),
        orderBy('createdAt'), where('createdAt', '>', Timestamp.fromMillis(0)), limitToLast(40));
      const snap = await assertSucceeds(getDocs(q));
      assert.equal(snap.size, 2);
      await assertSucceeds(getDocs(query(collection(db, 'conversations', cid, 'messages'), orderBy('createdAt'), limitToLast(40))));
    }
  });

  it('non-members and anonymous cannot read messages', async () => {
    const { cid, mid } = await conversationWithMessage(env);
    const carol = chatDb(env, 'carol');
    await assertFails(getDocs(query(collection(carol, 'conversations', cid, 'messages'), orderBy('createdAt'), limitToLast(40))));
    await assertFails(getDoc(doc(carol, 'conversations', cid, 'messages', mid)));
    await assertFails(getDoc(doc(anonDb(env), 'conversations', cid, 'messages', mid)));
    await assertFails(getDoc(doc(googleDb(env, 'alice'), 'conversations', cid, 'messages', mid)));
  });

  it('a party can open the (empty) thread of a conversation that does not exist yet', async () => {
    const snap = await assertSucceeds(getDocs(query(collection(chatDb(env, 'alice'), 'conversations/alice__bob/messages'),
      orderBy('createdAt'), limitToLast(40))));
    assert.equal(snap.size, 0);
    await assertFails(getDocs(query(collection(chatDb(env, 'carol'), 'conversations/alice__bob/messages'),
      orderBy('createdAt'), limitToLast(40))));
  });
});

// =====================================================================================================
describe('messages: reactions', () => {
  it('both members add, change and remove their own reaction', async () => {
    const { cid, mid } = await conversationWithMessage(env);
    for (const who of ['alice', 'bob']) {
      const ref = doc(chatDb(env, who), 'conversations', cid, 'messages', mid);
      await assertSucceeds(updateDoc(ref, new FieldPath('reactions', who), '❤️'));
      await assertSucceeds(updateDoc(ref, new FieldPath('reactions', who), '👍'));
    }
    let m = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.deepEqual(m.reactions, { alice: '👍', bob: '👍' });
    await assertSucceeds(updateDoc(doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid),
      new FieldPath('reactions', 'bob'), deleteField()));
    m = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.deepEqual(m.reactions, { alice: '👍' });
  });

  it('denies reacting as someone else, by a non-member, or with edits', async () => {
    const { cid, mid } = await conversationWithMessage(env);
    await updateDoc(doc(chatDb(env, 'alice'), 'conversations', cid, 'messages', mid), new FieldPath('reactions', 'alice'), '😂');
    const bobRef = doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid);
    await assertFails(updateDoc(bobRef, new FieldPath('reactions', 'alice'), '😡'));
    await assertFails(updateDoc(bobRef, new FieldPath('reactions', 'alice'), deleteField()));
    await assertFails(updateDoc(bobRef, { reactions: { bob: '❤️' } })); // wipes alice's
    await assertFails(updateDoc(bobRef, new FieldPath('reactions', 'bob'), '❤️', 'text', 'edited'));
    await assertFails(updateDoc(bobRef, new FieldPath('reactions', 'bob'), 5));
    await assertFails(updateDoc(bobRef, new FieldPath('reactions', 'bob'), ''));
    const carolRef = doc(chatDb(env, 'carol'), 'conversations', cid, 'messages', mid);
    await assertFails(updateDoc(carolRef, new FieldPath('reactions', 'carol'), '❤️'));
  });
});

// =====================================================================================================
describe('messages: unsend + edits + deletes', () => {
  function unsendBatch(db, cid, mid, { updatePreview }) {
    const batch = writeBatch(db);
    batch.update(doc(db, 'conversations', cid, 'messages', mid), {
      unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {},
    });
    if (updatePreview) {
      batch.update(doc(db, 'conversations', cid), new FieldPath('lastMessage', 'preview'), 'Unsent a message');
    }
    return batch.commit();
  }

  it('sender unsends the latest message and updates the inbox preview', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { type: 'text', text: 'oops' });
    await updateDoc(doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid), new FieldPath('reactions', 'bob'), '😮');
    await assertSucceeds(unsendBatch(chatDb(env, 'alice'), cid, mid, { updatePreview: true }));
    const m = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.equal(m.unsent, true);
    assert.equal(m.text, '');
    assert.deepEqual(m.reactions, {});
    const c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.lastMessage.preview, 'Unsent a message');
    assert.equal(c.lastMessage.type, 'text');
  });

  it('sender unsends an older image / artwork message (two separate writes work too)', async () => {
    const alice = chatDb(env, 'alice');
    const cid = await ensureConversation(alice, 'alice', 'bob');
    const img = await send(alice, 'alice', 'bob', { type: 'image', text: '', imageUrl: 'https://e.com/i.jpg', imageWidth: 10, imageHeight: 20 });
    const art = await send(alice, 'alice', 'bob', { type: 'artwork', text: '', artwork: { id: 'a1', title: 't', imageUrl: 'u', artistName: 'n' } });
    await send(chatDb(env, 'bob'), 'bob', 'alice', { text: 'latest', replyTo: { id: img, sender: 'alice', type: 'image', preview: 'Sent a photo' } });
    await assertSucceeds(unsendBatch(alice, cid, img, { updatePreview: false }));
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', art), {
      unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {},
    }));
    // alternative encoding: deleted fields + width/height cleared
    const img2 = await send(alice, 'alice', 'bob', { type: 'image', text: '', imageUrl: 'https://e.com/j.jpg', imageWidth: 10, imageHeight: 20 });
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', img2), {
      unsent: true, text: deleteField(), imageUrl: deleteField(), imageWidth: null, imageHeight: null,
      artwork: deleteField(), replyTo: deleteField(), reactions: {},
    }));
    // unsending again is a harmless no-op
    await assertSucceeds(unsendBatch(alice, cid, img, { updatePreview: false }));
  });

  it('shared profile: send and unsend allowed, malformed profiles denied', async () => {
    const alice = chatDb(env, 'alice');
    const cid = await ensureConversation(alice, 'alice', 'bob');
    const full = await assertSucceeds(send(alice, 'alice', 'bob', {
      type: 'profile', text: '',
      profile: { id: 'rembrandt-1', name: 'Rembrandt', avatar: 'https://e.com/r.jpg', subtitle: 'Artist' },
    }));
    // only the id is required
    await assertSucceeds(send(alice, 'alice', 'bob', { type: 'profile', text: '', profile: { id: 'carol' } }));
    // unsend exactly as the app writes it for a profile message
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', full), {
      unsent: true, text: '', imageUrl: null, artwork: null, profile: null, replyTo: null, reactions: {},
    }));

    const ref = doc(alice, 'conversations', cid, 'messages', 'bad-profile');
    await assertFails(setDoc(ref, messageData('alice', { type: 'profile', text: '', profile: null })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'profile', text: '', profile: { id: '' } })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'profile', text: '', profile: { id: 'x', followers: 5 } })));
    await assertFails(setDoc(ref, messageData('alice', { type: 'profile', text: '', profile: { id: 'x', name: 7 } })));

    // unsend that leaves the profile card behind is denied
    const kept = await send(alice, 'alice', 'bob', { type: 'profile', text: '', profile: { id: 'dave' } });
    await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', kept), {
      unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {},
    }));
  });

  it("denies unsending someone else's message or rewriting another's preview", async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'mine' });
    const bob = chatDb(env, 'bob');
    await assertFails(unsendBatch(bob, cid, mid, { updatePreview: false }));
    await assertFails(updateDoc(doc(bob, 'conversations', cid), new FieldPath('lastMessage', 'preview'), 'Unsent a message'));
    const carol = chatDb(env, 'carol');
    await assertFails(unsendBatch(carol, cid, mid, { updatePreview: false }));
  });

  it('denies editing text, partial unsend, un-unsending and other preview rewrites', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'original' });
    const alice = chatDb(env, 'alice');
    const ref = doc(alice, 'conversations', cid, 'messages', mid);
    await assertFails(updateDoc(ref, { text: 'edited' }));
    await assertFails(updateDoc(ref, { sender: 'bob' }));
    await assertFails(updateDoc(ref, { createdAt: serverTimestamp() }));
    await assertFails(updateDoc(ref, { type: 'like' }));
    await assertFails(updateDoc(ref, { unsent: true })); // text left behind
    await assertFails(updateDoc(ref, { unsent: true, text: '', imageUrl: 'https://evil' }));
    await assertFails(updateDoc(ref, { unsent: true, text: '', reactions: { alice: '❤️' } }));
    // wiping the content without flagging the message as unsent (a silent edit)
    await assertFails(updateDoc(ref, { text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {} }));
    await assertFails(updateDoc(ref, { unsent: 'yes', text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {} }));
    // an unsend may not touch the message's identity fields
    const wipe = { unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {} };
    await assertFails(updateDoc(ref, { ...wipe, type: 'like' }));
    await assertFails(updateDoc(ref, { ...wipe, sender: 'bob' }));
    await assertFails(updateDoc(ref, { ...wipe, createdAt: serverTimestamp() }));
    await assertFails(updateDoc(ref, { ...wipe, extra: 1 }));
    const convRef = doc(alice, 'conversations', cid);
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'preview'), 'something else'));
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'type'), 'unsent'));
    // the unsend preview may not carry other lastMessage changes along
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'preview'), 'Unsent a message', new FieldPath('lastMessage', 'type'), 'unsent'));
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'preview'), 'Unsent a message', new FieldPath('lastMessage', 'id'), 'other'));
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'preview'), 'Unsent a message', 'updatedAt', serverTimestamp()));
    await assertSucceeds(unsendBatch(alice, cid, mid, { updatePreview: true }));
    await assertFails(updateDoc(ref, { unsent: false, text: 'back' }));
    await assertFails(updateDoc(doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid), new FieldPath('reactions', 'bob'), '❤️'));
  });

  it('denies deleting messages', async () => {
    const { cid, mid } = await conversationWithMessage(env);
    await assertFails(deleteDoc(doc(chatDb(env, 'alice'), 'conversations', cid, 'messages', mid)));
    await assertFails(deleteDoc(doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid)));
  });
});

// =====================================================================================================
describe('messages: edit', () => {
  const MIN = 60 * 1000;
  const edit = (text) => ({ text, editedAt: serverTimestamp() });

  // ChatRepository.editText: the message, plus the inbox preview when it is still the last message
  function editBatch(db, cid, mid, text, { updatePreview }) {
    const batch = writeBatch(db);
    batch.update(doc(db, 'conversations', cid, 'messages', mid), edit(text));
    if (updatePreview) batch.update(doc(db, 'conversations', cid), new FieldPath('lastMessage', 'preview'), text);
    return batch.commit();
  }

  // A message as it looks some minutes after it was sent
  async function seedMessage(cid, mid, minutesAgo, extra = {}) {
    await seed(env, (db) => setDoc(doc(db, 'conversations', cid, 'messages', mid), {
      sender: 'alice',
      type: 'text',
      text: 'original',
      imageUrl: null,
      replyTo: null,
      reactions: {},
      createdAt: Timestamp.fromMillis(Date.now() - minutesAgo * MIN),
      unsent: false,
      ...extra,
    }));
  }

  it('the sender edits the latest message and the inbox preview follows; editing again works', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'helo' });
    const alice = chatDb(env, 'alice');
    await assertSucceeds(editBatch(alice, cid, mid, 'hello', { updatePreview: true }));
    let m = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.equal(m.text, 'hello');
    assert.ok(m.editedAt instanceof Timestamp);
    assert.equal(m.sender, 'alice');
    assert.equal(m.type, 'text');
    let c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.lastMessage.preview, 'hello');
    assert.equal(c.lastMessage.id, mid);
    assert.equal(c.unread.bob, 1); // an edit is not a new message

    await assertSucceeds(editBatch(alice, cid, mid, 'hello!', { updatePreview: true }));
    m = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.equal(m.text, 'hello!');
  });

  it('an older message is edited on its own; reactions and unsend still work on an edited message', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'first' });
    const alice = chatDb(env, 'alice');
    const bob = chatDb(env, 'bob');
    await send(bob, 'bob', 'alice', { text: 'second' });
    await assertSucceeds(editBatch(alice, cid, mid, 'first, fixed', { updatePreview: false }));
    assert.equal((await readAsAdmin(env, `conversations/${cid}`)).lastMessage.preview, 'second');

    await assertSucceeds(updateDoc(doc(bob, 'conversations', cid, 'messages', mid), new FieldPath('reactions', 'bob'), '👍'));
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', mid), {
      unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {},
    }));
    // gone is gone: an unsent message can't be brought back by editing it
    await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', mid), edit('back again')));
  });

  it('only for 15 minutes after sending, by the server clock', async () => {
    const alice = chatDb(env, 'alice');
    const cid = await ensureConversation(alice, 'alice', 'bob');
    await seedMessage(cid, 'recent', 14);
    await seedMessage(cid, 'old', 16);
    await seedMessage(cid, 'ancient', 60 * 24);
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', 'recent'), edit('still in time')));
    await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', 'old'), edit('too late')));
    await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', 'ancient'), edit('far too late')));
    assert.equal((await readAsAdmin(env, `conversations/${cid}/messages/old`)).text, 'original');
  });

  it("denies editing someone else's message, as a non-member, or from a non-chat session", async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'mine' });
    await assertFails(updateDoc(doc(chatDb(env, 'bob'), 'conversations', cid, 'messages', mid), edit('hijacked')));
    await assertFails(updateDoc(doc(chatDb(env, 'carol'), 'conversations', cid, 'messages', mid), edit('hijacked')));
    await assertFails(updateDoc(doc(googleDb(env, 'alice'), 'conversations', cid, 'messages', mid), edit('hijacked')));
    await assertFails(updateDoc(doc(anonDb(env), 'conversations', cid, 'messages', mid), edit('hijacked')));
    assert.equal((await readAsAdmin(env, `conversations/${cid}/messages/${mid}`)).text, 'mine');
  });

  it('denies empty or oversized text, a made-up edit time, an unmarked edit and edits of anything but the text', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'original' });
    const ref = doc(chatDb(env, 'alice'), 'conversations', cid, 'messages', mid);
    await assertFails(updateDoc(ref, edit('')));
    await assertFails(updateDoc(ref, edit('x'.repeat(4001))));
    await assertFails(updateDoc(ref, edit(42)));
    await assertFails(updateDoc(ref, { text: 'backdated', editedAt: Timestamp.fromMillis(Date.now() - 60 * MIN) }));
    await assertFails(updateDoc(ref, { text: 'postdated', editedAt: future() }));
    await assertFails(updateDoc(ref, { text: 'silent edit' })); // must be marked as edited
    await assertFails(updateDoc(ref, { ...edit('new'), sender: 'bob' }));
    await assertFails(updateDoc(ref, { ...edit('new'), type: 'like' }));
    await assertFails(updateDoc(ref, { ...edit('new'), createdAt: serverTimestamp() })); // would restart the 15 minutes
    await assertFails(updateDoc(ref, { ...edit('new'), reactions: { alice: '❤️' } }));
    await assertFails(updateDoc(ref, { ...edit('new'), imageUrl: 'https://e.com/x.jpg' }));
    await assertFails(updateDoc(ref, { ...edit('new'), sticker: true }));
    await assertSucceeds(updateDoc(ref, edit('x'.repeat(4000))));
  });

  it('denies editing photos, stickers, likes, shared posts and call rows', async () => {
    const alice = chatDb(env, 'alice');
    const cid = await ensureConversation(alice, 'alice', 'bob');
    const photo = await send(alice, 'alice', 'bob', { type: 'image', text: 'caption', imageUrl: 'https://e.com/p.jpg' });
    const like = await send(alice, 'alice', 'bob', { type: 'like', text: '' });
    const post = await send(alice, 'alice', 'bob', { type: 'artwork', text: '', artwork: { id: 'a1' } });
    for (const mid of [photo, like, post]) {
      await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', mid), edit('now a text')));
    }
    await seedMessage(cid, 'call-1', 1, { type: 'call', text: 'Missed video call', call: { id: 'call-1', kind: 'video', outcome: 'missed', durationSec: 0 } });
    await assertFails(updateDoc(doc(alice, 'conversations', cid, 'messages', 'call-1'), edit('Video call')));
  });

  it('the inbox preview only changes together with an edit of that very message', async () => {
    const { cid, mid } = await conversationWithMessage(env, 'alice', 'bob', { text: 'first' });
    const alice = chatDb(env, 'alice');
    const bob = chatDb(env, 'bob');
    const convRef = doc(alice, 'conversations', cid);
    // no edit in the write
    await assertFails(updateDoc(convRef, new FieldPath('lastMessage', 'preview'), 'rewritten'));
    // an empty or oversized preview, or more than the preview
    await assertFails(editBatch(alice, cid, mid, 'x'.repeat(300), { updatePreview: true }));
    const batch = writeBatch(alice);
    batch.update(doc(alice, 'conversations', cid, 'messages', mid), edit('edited'));
    batch.update(convRef, new FieldPath('lastMessage', 'preview'), 'edited', new FieldPath('lastMessage', 'id'), 'other');
    await assertFails(batch.commit());
    const bumped = writeBatch(alice);
    bumped.update(doc(alice, 'conversations', cid, 'messages', mid), edit('edited'));
    bumped.update(convRef, new FieldPath('lastMessage', 'preview'), 'edited', 'updatedAt', serverTimestamp());
    await assertFails(bumped.commit()); // an edit must not move the chat to the top of the inbox

    // once bob's message is the latest, alice's edit of her older one may not touch the preview
    await send(bob, 'bob', 'alice', { text: 'second' });
    await assertFails(editBatch(alice, cid, mid, 'first, fixed', { updatePreview: true }));
    assert.equal((await readAsAdmin(env, `conversations/${cid}`)).lastMessage.preview, 'second');

    // and editing an older message of hers does not let her rewrite the preview of her latest one
    const latest = await send(alice, 'alice', 'bob', { text: 'third' });
    const sneaky = writeBatch(alice);
    sneaky.update(doc(alice, 'conversations', cid, 'messages', mid), edit('first again'));
    sneaky.update(convRef, new FieldPath('lastMessage', 'preview'), 'not what the last message says');
    await assertFails(sneaky.commit());
    await assertSucceeds(editBatch(alice, cid, latest, 'third!', { updatePreview: true }));
  });
});

// =====================================================================================================
describe('stickers', () => {
  const ID = 'a'.repeat(64);
  const OTHER_ID = '0123456789abcdef'.repeat(4);
  const sticker = (extra = {}) => ({
    url: 'https://firebasestorage.googleapis.com/v0/b/bucket/o/stickers%2Falice%2F' + ID + '.webp?alt=media&token=t',
    width: 512,
    height: 512,
    animated: false,
    addedAt: serverTimestamp(),
    usedAt: serverTimestamp(),
    ...extra,
  });
  // A sticker travels as an image message flagged as one, with its own preview
  const stickerMessage = { type: 'image', text: '', imageUrl: 'https://e.com/s.webp', imageWidth: 512, imageHeight: 512 };
  const asSticker = { message: { sticker: true }, lastMessage: { preview: 'Sent a sticker' } };

  it('the owner adds stickers, reads the collection, moves one to the front and removes it', async () => {
    const alice = chatDb(env, 'alice');
    await assertSucceeds(setDoc(doc(alice, 'users/alice/stickers', ID), sticker()));
    await assertSucceeds(setDoc(doc(alice, 'users/alice/stickers', OTHER_ID), sticker({ animated: true, width: 300, height: 180 })));
    const mine = await assertSucceeds(getDocs(query(collection(alice, 'users/alice/stickers'), orderBy('usedAt', 'desc'), limit(300))));
    assert.equal(mine.size, 2);
    // sending it: only usedAt changes
    await assertSucceeds(updateDoc(doc(alice, 'users/alice/stickers', ID), { usedAt: serverTimestamp() }));
    await assertSucceeds(deleteDoc(doc(alice, 'users/alice/stickers', OTHER_ID)));
    assert.equal(await readAsAdmin(env, `users/alice/stickers/${OTHER_ID}`), undefined);
  });

  it("a collection is private: nobody else reads or writes it", async () => {
    await seed(env, (db) => setDoc(doc(db, 'users/alice/stickers', ID), sticker({ addedAt: Timestamp.now(), usedAt: Timestamp.now() })));
    for (const db of [chatDb(env, 'bob'), googleDb(env, 'alice'), anonDb(env)]) {
      await assertFails(getDoc(doc(db, 'users/alice/stickers', ID)));
      await assertFails(getDocs(collection(db, 'users/alice/stickers')));
      await assertFails(setDoc(doc(db, 'users/alice/stickers', OTHER_ID), sticker()));
      await assertFails(updateDoc(doc(db, 'users/alice/stickers', ID), { usedAt: serverTimestamp() }));
      await assertFails(deleteDoc(doc(db, 'users/alice/stickers', ID)));
    }
  });

  it('denies malformed stickers, client times, ids that are not a hash, and edits', async () => {
    const alice = chatDb(env, 'alice');
    const ref = doc(alice, 'users/alice/stickers', ID);
    await assertFails(setDoc(doc(alice, 'users/alice/stickers', 'my-sticker'), sticker()));
    await assertFails(setDoc(doc(alice, 'users/alice/stickers', 'A'.repeat(64)), sticker()));
    await assertFails(setDoc(ref, sticker({ url: '' })));
    await assertFails(setDoc(ref, sticker({ url: 7 })));
    await assertFails(setDoc(ref, sticker({ width: 0 })));
    await assertFails(setDoc(ref, sticker({ height: 5000 })));
    await assertFails(setDoc(ref, sticker({ width: '512' })));
    await assertFails(setDoc(ref, sticker({ animated: 'yes' })));
    await assertFails(setDoc(ref, sticker({ pack: 'cats' })));
    await assertFails(setDoc(ref, sticker({ addedAt: Timestamp.fromMillis(0) })));
    await assertFails(setDoc(ref, sticker({ usedAt: future() })));
    const { animated, ...withoutAnimated } = sticker();
    await assertFails(setDoc(ref, withoutAnimated));

    await assertSucceeds(setDoc(ref, sticker()));
    // once stored, a sticker's picture cannot be swapped and it cannot be pushed to the front with a made-up time
    await assertFails(updateDoc(ref, { url: 'https://evil.example/x.webp' }));
    await assertFails(updateDoc(ref, { usedAt: future() }));
    await assertFails(updateDoc(ref, { usedAt: serverTimestamp(), width: 64 }));
    await assertFails(updateDoc(ref, { addedAt: serverTimestamp() }));
  });

  it('a sticker is sent as an image message flagged as one, replied to, reacted to and unsent like any other', async () => {
    const alice = chatDb(env, 'alice');
    const bob = chatDb(env, 'bob');
    const cid = await ensureConversation(alice, 'alice', 'bob');
    const mid = await assertSucceeds(send(alice, 'alice', 'bob', stickerMessage, asSticker));
    const sent = await readAsAdmin(env, `conversations/${cid}/messages/${mid}`);
    assert.equal(sent.type, 'image');
    assert.equal(sent.sticker, true);
    const c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.lastMessage.type, 'image');
    assert.equal(c.lastMessage.preview, 'Sent a sticker');

    await assertSucceeds(updateDoc(doc(bob, 'conversations', cid, 'messages', mid), new FieldPath('reactions', 'bob'), '😂'));
    await assertSucceeds(send(bob, 'bob', 'alice', {
      ...stickerMessage,
      replyTo: { id: mid, sender: 'alice', type: 'image', preview: 'Sent a sticker' },
    }, asSticker));
    // unsend exactly as the app writes it: the flag stays, the picture goes
    await assertSucceeds(updateDoc(doc(alice, 'conversations', cid, 'messages', mid), {
      unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {},
    }));
    // an explicit "not a sticker" is fine on any message
    await assertSucceeds(send(alice, 'alice', 'bob', { text: 'plain' }, { message: { sticker: false } }));
  });

  it('denies the sticker flag on anything that is not an image, a flag that is not a boolean, and a sticker without a picture', async () => {
    const alice = chatDb(env, 'alice');
    await ensureConversation(alice, 'alice', 'bob');
    await assertFails(send(alice, 'alice', 'bob', { text: 'hi' }, { message: { sticker: true } }));
    await assertFails(send(alice, 'alice', 'bob', { type: 'like', text: '' }, { message: { sticker: true } }));
    await assertFails(send(alice, 'alice', 'bob', stickerMessage, { message: { sticker: 'yes' } }));
    await assertFails(send(alice, 'alice', 'bob', { ...stickerMessage, imageUrl: null }, asSticker));
    await assertFails(send(alice, 'alice', 'bob', { ...stickerMessage, imageUrl: '' }, asSticker));
    // the flag cannot be put on (or taken off) a message afterwards
    const photo = await send(alice, 'alice', 'bob', { type: 'image', text: '', imageUrl: 'https://e.com/p.jpg' });
    await assertFails(updateDoc(doc(alice, 'conversations/alice__bob/messages', photo), { sticker: true }));
  });
});

// =====================================================================================================
describe('calls (written by the backend only)', () => {
  const call = (extra = {}) => ({
    usernames: ['alice', 'bob'],
    conversationId: 'alice__bob',
    caller: 'alice',
    callee: 'bob',
    kind: 'video',
    status: 'ringing',
    createdAt: Timestamp.now(),
    answeredAt: null,
    endedAt: null,
    endedBy: null,
    durationSec: 0,
    ...extra,
  });

  // What CallService writes when a call is over: the row in the thread and the inbox preview
  async function seedCallRow(cid, outcome = 'missed', preview = 'Missed video call') {
    await seed(env, async (db) => {
      await setDoc(doc(db, 'conversations', cid, 'messages', 'call-1'), {
        sender: 'alice',
        type: 'call',
        text: preview,
        call: { id: 'call-1', kind: 'video', outcome, durationSec: 0 },
        reactions: {},
        unsent: false,
        createdAt: Timestamp.now(),
      });
      await updateDoc(doc(db, 'conversations', cid),
        new FieldPath('lastMessage'), { id: 'call-1', sender: 'alice', type: 'call', preview, createdAt: Timestamp.now() },
        new FieldPath('updatedAt'), Timestamp.now(),
        new FieldPath('unread', 'bob'), increment(1));
    });
  }

  it('both participants read (listen to) their call; nobody else does', async () => {
    await seed(env, (db) => setDoc(doc(db, 'calls/c1'), call()));
    for (const who of ['alice', 'bob']) {
      const snap = await assertSucceeds(getDoc(doc(chatDb(env, who), 'calls/c1')));
      assert.equal(snap.data().status, 'ringing');
    }
    await assertFails(getDoc(doc(chatDb(env, 'carol'), 'calls/c1')));
    await assertFails(getDoc(doc(anonDb(env), 'calls/c1')));
    // a Phone/Google session whose uid happens to match is not the chat session
    await assertFails(getDoc(doc(googleDb(env, 'alice'), 'calls/c1')));
    // a call that does not exist tells nothing, not even to a signed-in user
    await assertFails(getDoc(doc(chatDb(env, 'alice'), 'calls/nope')));
  });

  it('nobody lists calls, not even their own', async () => {
    await seed(env, (db) => setDoc(doc(db, 'calls/c1'), call()));
    const alice = chatDb(env, 'alice');
    await assertFails(getDocs(collection(alice, 'calls')));
    await assertFails(getDocs(query(collection(alice, 'calls'), where('usernames', 'array-contains', 'alice'))));
  });

  it('clients cannot start, answer, end or delete a call themselves', async () => {
    await seed(env, (db) => setDoc(doc(db, 'calls/c1'), call()));
    for (const who of ['alice', 'bob', 'carol']) {
      const db = chatDb(env, who);
      await assertFails(setDoc(doc(db, 'calls/c2'), call()));
      await assertFails(updateDoc(doc(db, 'calls/c1'), { status: 'accepted' }));
      await assertFails(updateDoc(doc(db, 'calls/c1'), { status: 'ended', durationSec: 3600 }));
      await assertFails(updateDoc(doc(db, 'calls/c1'), { usernames: ['alice', who] }));
      await assertFails(deleteDoc(doc(db, 'calls/c1')));
    }
    assert.equal((await readAsAdmin(env, 'calls/c1')).status, 'ringing');
  });

  it("members read a call's row in the thread", async () => {
    const { cid } = await conversationWithMessage(env);
    await seedCallRow(cid);
    for (const who of ['alice', 'bob']) {
      const snap = await assertSucceeds(getDoc(doc(chatDb(env, who), 'conversations', cid, 'messages', 'call-1')));
      assert.equal(snap.data().call.outcome, 'missed');
    }
    await assertFails(getDoc(doc(chatDb(env, 'carol'), 'conversations', cid, 'messages', 'call-1')));
  });

  it('clients cannot write call rows: not as a message, a reply target or a preview', async () => {
    const { cid, mid } = await conversationWithMessage(env);
    const alice = chatDb(env, 'alice');
    const row = { ...messageData('alice', { type: 'call', text: 'Video call' }), call: { id: 'x', kind: 'video', outcome: 'completed', durationSec: 9999 } };
    await assertFails(setDoc(doc(alice, 'conversations', cid, 'messages', 'fake-call'), row));
    await assertFails(setDoc(doc(alice, 'conversations', cid, 'messages', 'fake-call'), messageData('alice', { type: 'call', text: 'Video call' })));
    await assertFails(send(alice, 'alice', 'bob', { type: 'call', text: 'Missed video call' }, { lastMessage: { preview: 'Missed video call' } }));
    // a normal message may not carry a call log either
    await assertFails(setDoc(doc(alice, 'conversations', cid, 'messages', 'fake-call'),
      { ...messageData('alice'), call: { id: 'x', kind: 'audio', outcome: 'missed', durationSec: 0 } }));
    await assertFails(send(alice, 'alice', 'bob', { text: 're', replyTo: { id: mid, sender: 'alice', type: 'call', preview: 'Video call' } }));
  });

  it("a call's row cannot be reacted to, unsent, edited or deleted", async () => {
    const { cid } = await conversationWithMessage(env);
    await seedCallRow(cid);
    for (const who of ['alice', 'bob']) {
      const ref = doc(chatDb(env, who), 'conversations', cid, 'messages', 'call-1');
      await assertFails(updateDoc(ref, new FieldPath('reactions', who), '❤️'));
      await assertFails(updateDoc(ref, { unsent: true, text: '', imageUrl: null, artwork: null, replyTo: null, reactions: {} }));
      await assertFails(updateDoc(ref, new FieldPath('call', 'outcome'), 'completed'));
      await assertFails(updateDoc(ref, { text: 'Video call' }));
      await assertFails(deleteDoc(ref));
    }
    // the caller cannot disguise a missed call in the inbox either
    await assertFails(updateDoc(doc(chatDb(env, 'alice'), 'conversations', cid), new FieldPath('lastMessage', 'preview'), 'Unsent a message'));
    const row = await readAsAdmin(env, `conversations/${cid}/messages/call-1`);
    assert.equal(row.text, 'Missed video call');
    assert.deepEqual(row.reactions, {});
  });

  it('the chat goes on after a call: mark read, reply, send', async () => {
    const { cid } = await conversationWithMessage(env);
    await seedCallRow(cid);
    const bob = chatDb(env, 'bob');
    assert.equal((await readAsAdmin(env, `conversations/${cid}`)).unread.bob, 2);
    // bob opens the thread
    await assertSucceeds(updateDoc(doc(bob, 'conversations', cid),
      new FieldPath('unread', 'bob'), 0,
      new FieldPath('lastRead', 'bob'), serverTimestamp(),
      new FieldPath('markedUnread', 'bob'), deleteField()));
    await assertSucceeds(send(bob, 'bob', 'alice', { text: 'sorry, missed your call' }));
    await assertSucceeds(send(chatDb(env, 'alice'), 'alice', 'bob', { text: 'np' }));
    const c = await readAsAdmin(env, `conversations/${cid}`);
    assert.equal(c.lastMessage.type, 'text');
    assert.deepEqual(c.unread, { alice: 0, bob: 1 });
  });
});

// =====================================================================================================
describe('everything else', () => {
  it('unknown collections are denied', async () => {
    const db = chatDb(env, 'alice');
    await assertFails(getDoc(doc(db, 'secrets/x')));
    await assertFails(setDoc(doc(db, 'secrets/x'), { a: 1 }));
    await assertFails(setDoc(doc(db, 'users/alice/other/x'), { a: 1 }));
    await assertFails(setDoc(doc(db, 'conversations/alice__bob/other/x'), { a: 1 }));
  });

  it('unauthenticated clients can do nothing in chat', async () => {
    await ensureConversation(chatDb(env, 'alice'), 'alice', 'bob');
    const db = anonDb(env);
    await assertFails(setDoc(doc(db, 'conversations/alice__bob/messages/m'), messageData('alice')));
    await assertFails(updateDoc(doc(db, 'conversations/alice__bob'), new FieldPath('typing', 'alice'), serverTimestamp()));
    await assertFails(setDoc(doc(db, 'users/alice'), { username: 'alice', lastActive: serverTimestamp() }));
  });

  it('cid helper matches the app scheme', () => {
    assert.equal(cidOf('bob', 'alice'), 'alice__bob');
  });
});
