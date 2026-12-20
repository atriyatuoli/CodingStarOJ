import type { ProblemTagCategory } from '../../types';

const builtIn: Record<ProblemTagCategory, string> = {
  ALGORITHM: '算法', DATA_STRUCTURE: '数据结构', TECHNIQUE: '技巧', SYNTAX: '语法'
};

export function tagCategories(names: Iterable<string>) {
  const categories = new Map(Object.entries(builtIn));
  for (const name of names) {
    if (!categories.has(name)) categories.set(name, name);
  }
  return categories;
}
