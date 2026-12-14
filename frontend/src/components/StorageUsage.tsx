import { formatBytes } from '../app/format';

export interface StorageUsageProps {
  quota: {
    quotaBytes: number;
    usedBytes: number;
    reservedBytes: number;
  };
}

/** How much of the quota is taken, counting the bytes reserved by uploads in progress. */
export function StorageUsage({ quota }: StorageUsageProps) {
  const used = quota.usedBytes + quota.reservedBytes;
  const text = `${formatBytes(used)} of ${formatBytes(quota.quotaBytes)} used`;

  return (
    <div className="storage">
      <meter
        className="storage__meter"
        min={0}
        max={quota.quotaBytes}
        value={used}
        aria-label="Storage used"
        aria-valuetext={text}
      />
      <p className="storage__text">{text}</p>
    </div>
  );
}
