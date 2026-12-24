import { useEffect, useRef, useState } from 'react';
import { AlertTriangle, Pause, Play, RotateCcw, RotateCw, Volume2 } from 'lucide-react';
import { formatDuration } from '../../utils/format';

interface AudioPlayerProps {
  src: string;
  initialDuration?: number | null;
}

const RATES = [1, 1.25, 1.5, 2] as const;

export function AudioPlayer({ src, initialDuration }: AudioPlayerProps) {
  const audioRef = useRef<HTMLAudioElement | null>(null);
  const [playing, setPlaying] = useState(false);
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState<number>(initialDuration ?? 0);
  const [rateIndex, setRateIndex] = useState(0);
  const [error, setError] = useState(false);

  useEffect(() => {
    setPlaying(false);
    setCurrentTime(0);
    setDuration(initialDuration ?? 0);
    setError(false);
    const el = audioRef.current;
    if (el) {
      el.pause();
      el.currentTime = 0;
      el.playbackRate = RATES[rateIndex];
    }
  }, [src, initialDuration]);

  useEffect(() => {
    if (audioRef.current) {
      audioRef.current.playbackRate = RATES[rateIndex];
    }
  }, [rateIndex]);

  function togglePlay() {
    const el = audioRef.current;
    if (!el || error) return;
    if (el.paused) {
      el.play().catch(() => {
        setError(true);
      });
    } else {
      el.pause();
    }
  }

  function skip(delta: number) {
    const el = audioRef.current;
    if (!el) return;
    const max = Number.isFinite(el.duration) && el.duration > 0 ? el.duration : duration;
    const next = Math.max(0, Math.min(max || 0, el.currentTime + delta));
    el.currentTime = next;
    setCurrentTime(next);
  }

  function handleSeek(nextTime: number) {
    const el = audioRef.current;
    if (!el) return;
    el.currentTime = nextTime;
    setCurrentTime(nextTime);
  }

  function cycleRate() {
    setRateIndex((prev) => (prev + 1) % RATES.length);
  }

  const effectiveDuration = duration > 0 ? duration : initialDuration ?? 0;
  const progress =
    effectiveDuration > 0 ? Math.min(100, Math.max(0, (currentTime / effectiveDuration) * 100)) : 0;

  return (
    <div className="rounded-[24px] bg-accent-soft px-4 py-3.5 text-on-primary-container">
      <audio
        ref={audioRef}
        src={src}
        preload="metadata"
        onPlay={() => setPlaying(true)}
        onPause={() => setPlaying(false)}
        onEnded={() => setPlaying(false)}
        onLoadedMetadata={(e) => {
          const d = e.currentTarget.duration;
          if (Number.isFinite(d) && d > 0) setDuration(d);
        }}
        onDurationChange={(e) => {
          const d = e.currentTarget.duration;
          if (Number.isFinite(d) && d > 0) setDuration(d);
        }}
        onTimeUpdate={(e) => setCurrentTime(e.currentTarget.currentTime)}
        onError={() => {
          setPlaying(false);
          setError(true);
        }}
      />

      {error ? (
        <div className="flex items-center justify-between gap-2 text-xs">
          <span className="inline-flex items-center gap-1.5 font-medium text-danger">
            <AlertTriangle className="h-4 w-4" />
            Не удалось загрузить аудиопоток
          </span>
          <button
            type="button"
            onClick={() => {
              setError(false);
              audioRef.current?.load();
            }}
            className="rounded-full bg-surface px-3.5 py-1.5 text-xs font-medium text-ink transition hover:bg-hover"
          >
            Повторить
          </button>
        </div>
      ) : (
        <div className="flex items-center gap-3">
          {/* Play / Pause */}
          <button
            type="button"
            onClick={togglePlay}
            aria-label={playing ? 'Пауза' : 'Воспроизвести'}
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-accent text-accent-ink transition hover:bg-accent-hover"
          >
            {playing ? <Pause className="h-4.5 w-4.5" /> : <Play className="ml-0.5 h-4.5 w-4.5" />}
          </button>

          {/* Skip -10 / +10 */}
          <div className="hidden items-center gap-1 sm:flex">
            <button
              type="button"
              onClick={() => skip(-10)}
              title="Назад на 10 сек"
              aria-label="Назад на 10 секунд"
              className="flex h-8 w-8 items-center justify-center rounded-full bg-surface/70 text-ink transition hover:bg-surface"
            >
              <RotateCcw className="h-3.5 w-3.5" />
            </button>
            <button
              type="button"
              onClick={() => skip(10)}
              title="Вперёд на 10 сек"
              aria-label="Вперёд на 10 секунд"
              className="flex h-8 w-8 items-center justify-center rounded-full bg-surface/70 text-ink transition hover:bg-surface"
            >
              <RotateCw className="h-3.5 w-3.5" />
            </button>
          </div>

          {/* Scrubber & time */}
          <div className="flex min-w-0 flex-1 flex-col gap-1.5">
            <input
              type="range"
              min={0}
              max={effectiveDuration || 1}
              step={0.1}
              value={Math.min(currentTime, effectiveDuration || 1)}
              onChange={(e) => handleSeek(Number(e.target.value))}
              aria-label="Позиция воспроизведения"
              className="audio-scrubber w-full"
              style={{
                background: `linear-gradient(to right, var(--color-accent) ${progress}%, color-mix(in srgb, var(--color-on-primary-container) 22%, transparent) ${progress}%)`,
                height: '5px',
                borderRadius: '9999px',
              }}
            />
            <div className="flex items-center justify-between font-mono text-[11px] font-medium tabular-nums text-on-primary-container/80">
              <span>{formatDuration(currentTime) || '0:00'}</span>
              <span className="inline-flex items-center gap-1">
                <Volume2 className="h-3 w-3 opacity-75" />
                {formatDuration(effectiveDuration) || '0:00'}
              </span>
            </div>
          </div>

          {/* Speed pill */}
          <button
            type="button"
            onClick={cycleRate}
            title="Скорость воспроизведения"
            className="shrink-0 rounded-full bg-surface px-3 py-1.5 font-mono text-xs font-semibold tabular-nums text-ink transition hover:bg-hover"
          >
            {RATES[rateIndex]}×
          </button>
        </div>
      )}
    </div>
  );
}
