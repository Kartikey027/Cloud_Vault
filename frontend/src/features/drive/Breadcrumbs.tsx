import { Link } from 'react-router';
import { folderPath, type TrailEntry } from './trail';

/** The path from the drive root to the folder being shown. */
export function Breadcrumbs({ trail }: { trail: readonly TrailEntry[] }) {
  return (
    <nav className="breadcrumbs" aria-label="Breadcrumb">
      <ol className="breadcrumbs__list">
        {trail.map((entry, index) => {
          const current = index === trail.length - 1;
          return (
            <li className="breadcrumbs__item" key={entry.id ?? 'root'}>
              {current ? (
                <span className="breadcrumbs__current" aria-current="page">
                  {entry.name}
                </span>
              ) : (
                <>
                  <Link className="breadcrumbs__link" to={folderPath(entry.id)}>
                    {entry.name}
                  </Link>
                  <span className="breadcrumbs__separator" aria-hidden="true">
                    /
                  </span>
                </>
              )}
            </li>
          );
        })}
      </ol>
    </nav>
  );
}
