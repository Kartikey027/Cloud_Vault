import { formatDateTime } from '../../app/format';
import { useDocumentTitle } from '../../app/useDocumentTitle';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { Spinner } from '../../components/Spinner';
import { describeActivity } from './describe';
import { useActivity } from './queries';

/** What has happened in the user's account, newest first: the audit trail the API keeps for them. */
export function ActivityPage() {
  const { data, isPending, isError, error, hasNextPage, isFetchingNextPage, fetchNextPage, refetch } = useActivity();
  const events = data?.pages.flatMap((page) => page.items) ?? [];

  useDocumentTitle('Activity');

  return (
    <section className="activity" aria-labelledby="activity-heading">
      <h1 id="activity-heading">Activity</h1>
      <p className="activity__intro">Everything that has happened in your account, newest first.</p>
      {isPending ? (
        <Spinner label="Loading activity" />
      ) : isError ? (
        <div className="drive__error">
          <Alert
            tone="error"
            title="Could not load your activity"
            requestId={error instanceof ApiError ? error.requestId : null}
          >
            {asApiError(error).message}
          </Alert>
          <div className="drive__error-actions">
            <Button variant="secondary" onClick={() => void refetch()}>
              Try again
            </Button>
          </div>
        </div>
      ) : events.length === 0 ? (
        <p className="drive__empty">Nothing has happened in this account yet.</p>
      ) : (
        <>
          <ol className="activity__list" aria-label="Activity">
            {events.map((event) => {
              const { title, detail } = describeActivity(event);
              return (
                <li className="activity__item" key={event.id}>
                  <span className="activity__title">{title}</span>
                  {detail && <span className="activity__detail">{detail}</span>}
                  <time className="activity__time" dateTime={event.createdAt}>
                    {formatDateTime(event.createdAt)}
                  </time>
                </li>
              );
            })}
          </ol>
          {hasNextPage && (
            <div className="drive__more">
              <Button variant="secondary" onClick={() => void fetchNextPage()} loading={isFetchingNextPage}>
                Load more
              </Button>
            </div>
          )}
        </>
      )}
    </section>
  );
}
