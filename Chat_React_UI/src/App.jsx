import React, { useEffect, useRef, useState } from 'react';

const MAX_MESSAGE_SIZE = 4096;
const statusLabels = {
  disconnected: 'Disconnected',
  connecting: 'Connecting',
  connected: 'Connected',
};

const shortTime = new Intl.DateTimeFormat(undefined, { hour: 'numeric', minute: '2-digit' });

function senderHue(senderId) {
  let hash = 0;
  for (const character of senderId) hash = Math.imul(hash, 31) + character.codePointAt(0);
  return (hash >>> 0) / 2 ** 32 * 360;
}

function mergeHistory(history, liveMessages) {
  const messagesById = new Map(history.map((message) => [message.messageId, message]));
  for (const message of liveMessages) messagesById.set(message.messageId, message);

  return [...messagesById.values()].sort((first, second) => {
    // Compare the UTC timestamps without rounding their fractional seconds.
    const firstTime = first.timestamp.slice(0, -1);
    const secondTime = second.timestamp.slice(0, -1);
    if (firstTime !== secondTime) return firstTime < secondTime ? -1 : 1;
    return first.messageId.localeCompare(second.messageId);
  });
}

function Message({ message, own, hue }) {
  const tooltipId = `time-${message.messageId}`;
  const fullTime = message.timestamp.replace('T', ' ').replace(/Z$/, ' UTC');

  return (
    <article className={`message${own ? ' own-message' : ''}`} style={{ '--sender-hue': hue }}>
      <div className="message-meta">
        <span>{own ? 'You' : message.sender}</span>
        <time dateTime={message.timestamp}>{shortTime.format(Date.parse(message.timestamp))}</time>
      </div>
      <div className="message-bubble" tabIndex={0} aria-describedby={tooltipId}>
        <p>{message.text}</p>
        <time className="timestamp-tooltip" id={tooltipId} role="tooltip" dateTime={message.timestamp}>
          {fullTime}
        </time>
      </div>
    </article>
  );
}

export default function App() {
  const [status, setStatus] = useState('disconnected');
  const [profile, setProfile] = useState(null);
  const [profilePending, setProfilePending] = useState(false);
  const [messages, setMessages] = useState([]);
  const [historyPending, setHistoryPending] = useState(false);
  const [draft, setDraft] = useState('');
  const [error, setError] = useState('');
  const socketRef = useRef(null);
  const logRef = useRef(null);
  const followLatest = useRef(true);

  useEffect(() => () => socketRef.current?.close(), []);

  useEffect(() => {
    if (followLatest.current) logRef.current.scrollTop = logRef.current.scrollHeight;
  }, [messages]);

  useEffect(() => {
    if (status !== 'connected') return;
    const socket = socketRef.current;
    const controller = new AbortController();
    const isCurrent = () => !controller.signal.aborted && socketRef.current === socket;

    async function loadHistory() {
      try {
        const response = await fetch('/api/messages/get-all', { method: 'POST', signal: controller.signal });
        if (!response.ok) throw new Error('History request failed');
        const history = await response.json();
        if (isCurrent()) setMessages((previous) => mergeHistory(history, previous));
      } catch {
        if (isCurrent()) setError('Could not load chat history. Reconnect to try again.');
      } finally {
        if (isCurrent()) setHistoryPending(false);
      }
    }

    loadHistory();
    return () => controller.abort();
  }, [status]);

  async function chooseProfile(event) {
    event.preventDefault();
    const username = new FormData(event.currentTarget).get('username').trim();
    if (!/^[A-Za-z0-9_-]{1,24}$/.test(username)) {
      setError('Use 1 to 24 letters, digits, underscores, or hyphens.');
      return;
    }

    setProfilePending(true);
    setError('');
    try {
      const response = await fetch('/api/profiles', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username }),
      });
      if (!response.ok) throw new Error('Profile request failed');
      setProfile(await response.json());
    } catch {
      setError('Could not load your profile. Check that the chat server is running and try again.');
    } finally {
      setProfilePending(false);
    }
  }

  function connect() {
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = new URL('/chat', `${protocol}//${window.location.host}`);
    url.searchParams.set('userId', profile.userId);
    const socket = new WebSocket(url);
    socketRef.current = socket;
    setStatus('connecting');
    setError('');

    socket.onmessage = ({ data }) => {
      if (socketRef.current !== socket) return;

      let event;
      try {
        event = JSON.parse(data);
      } catch {
        setError('The server sent an invalid chat response.');
        return;
      }

      switch (event.type) {
        case 'connected':
          setHistoryPending(true);
          setStatus('connected');
          break;
        case 'message_created':
          setMessages((previous) => previous.some((message) => message.messageId === event.messageId)
            ? previous
            : [...previous, event]);
          break;
        case 'error':
          setError(event.message);
          break;
      }
    };

    socket.onerror = () => {
      if (socketRef.current === socket) setError('Could not reach the chat server.');
    };

    socket.onclose = ({ code }) => {
      if (socketRef.current !== socket) return;
      socketRef.current = null;
      setStatus('disconnected');
      if (code !== 1000) {
        setError((previous) => previous || 'The connection closed. Connect to rejoin the conversation.');
      }
    };
  }

  function toggleConnection() {
    if (!profile) return;
    const socket = socketRef.current;
    if (!socket) {
      connect();
      return;
    }

    socketRef.current = null;
    socket.close(1000);
    setStatus('disconnected');
    setError('');
  }

  function sendMessage(event) {
    event.preventDefault();
    const socket = socketRef.current;
    if (status !== 'connected' || socket?.readyState !== WebSocket.OPEN || !draft.trim()) return;

    const payload = JSON.stringify({ type: 'send_message', text: draft });
    if (payload.length > MAX_MESSAGE_SIZE) {
      setError('That message is too long. Shorten it and try again.');
      return;
    }

    socket.send(payload);
    setDraft('');
    setError('');
  }

  function handleComposerKey(event) {
    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      event.currentTarget.form.requestSubmit();
    }
  }

  const colors = new Map();
  const usedHues = new Set();
  const renderedMessages = messages.map((message) => {
    const senderKey = message.senderId ?? `legacy:${message.sender}`;
    if (!colors.has(senderKey)) {
      let hue = senderHue(senderKey);
      while (usedHues.has(hue)) hue = (hue + 137.508) % 360;
      usedHues.add(hue);
      colors.set(senderKey, hue);
    }
    return <Message key={message.messageId} message={message} own={message.senderId === profile?.userId} hue={colors.get(senderKey)} />;
  });
  const connected = status === 'connected';

  return (
    <main className="chat-app">
      <header className="app-header">
        <div className="wordmark">
          <span className="app-mark" aria-hidden="true">#</span>
          <span>HashedThread</span>
        </div>
        <div className="connection-controls">
          <span className={`status ${status}`} role="status">{statusLabels[status]}</span>
          <button className={`connection-button${status === 'disconnected' ? ' connect-button' : ''}`} type="button" onClick={toggleConnection} disabled={!profile}>
            {status === 'disconnected' ? 'Connect' : 'Disconnect'}
          </button>
        </div>
      </header>

      <section className="room" aria-labelledby="room-title">
        <header className="room-header">
          <div className="room-title">
            <span className="room-mark" aria-hidden="true">#</span>
            <h1 id="room-title">Group chat</h1>
          </div>
          <div className="identity">
            <span className="identity-label">Your username</span>
            <strong>{profile?.username ?? '—'}</strong>
          </div>
        </header>

        <div className="conversation" role="log" aria-label="Chat messages" ref={logRef} onScroll={(event) => {
          const { scrollHeight, scrollTop, clientHeight } = event.currentTarget;
          followLatest.current = scrollHeight - scrollTop - clientHeight < 80;
        }}>
          {!profile ? (
            <form className="profile-form" onSubmit={chooseProfile}>
              <label htmlFor="username">Choose your username</label>
              <input id="username" name="username" autoComplete="username" maxLength={24} required />
              {error && <p className="error-message" role="alert">{error}</p>}
              <button className="connection-button connect-button" disabled={profilePending}>
                {profilePending ? 'Loading…' : 'Continue'}
              </button>
            </form>
          ) : messages.length ? renderedMessages : (
            <div className="empty-state">
              <div className="empty-mark" aria-hidden="true"><i /><i /></div>
              {connected && historyPending ? <h2>Loading chat history…</h2> : (
                <>
                  <h2>No messages yet</h2>
                  <p>{connected ? 'Send a message to start the conversation.' : 'Connect to join the conversation.'}</p>
                </>
              )}
            </div>
          )}
        </div>

        <footer className="composer-area">
          {profile && error && <p className="error-message" role="alert">{error}</p>}
          <form className="composer" onSubmit={sendMessage}>
            <textarea aria-label="Message" placeholder="Write a message…" rows={1} disabled={!connected}
              value={draft} onChange={(event) => setDraft(event.target.value)} onKeyDown={handleComposerKey} />
            <button className="send-button" type="submit" disabled={!connected || !draft.trim()}>Send</button>
          </form>
          <p className="composer-hint">Enter to send · Shift + Enter for a new line</p>
        </footer>
      </section>
    </main>
  );
}
