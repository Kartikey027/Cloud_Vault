import { isSortField, isSortOrder, type SortField, type SortOrder } from './driveApi';

/** The four orders the API offers, as one choice. */
export const SORT_OPTIONS = [
  { value: 'name:asc', label: 'Name (A to Z)' },
  { value: 'name:desc', label: 'Name (Z to A)' },
  { value: 'createdAt:desc', label: 'Newest first' },
  { value: 'createdAt:asc', label: 'Oldest first' },
] as const;

export interface ListingOrder {
  sort: SortField;
  order: SortOrder;
}

export const DEFAULT_ORDER: ListingOrder = { sort: 'name', order: 'asc' };

/** The order the address asks for, or the default when it names none or one the API does not offer. */
export function sortFromParams(searchParams: URLSearchParams): ListingOrder {
  const sort = searchParams.get('sort');
  const order = searchParams.get('order');
  return {
    sort: isSortField(sort) ? sort : DEFAULT_ORDER.sort,
    order: isSortOrder(order) ? order : DEFAULT_ORDER.order,
  };
}

/**
 * The search parameters for a choice of the sort control: `name:asc` is the default and is left
 * out of the address. `null` for a value that is not one of the four choices.
 */
export function sortToParams(choice: string): Record<string, string> | null {
  const [rawSort, rawOrder] = choice.split(':');
  const sort = rawSort ?? null;
  const order = rawOrder ?? null;
  if (!isSortField(sort) || !isSortOrder(order)) {
    return null;
  }
  return sort === DEFAULT_ORDER.sort && order === DEFAULT_ORDER.order ? {} : { sort, order };
}
