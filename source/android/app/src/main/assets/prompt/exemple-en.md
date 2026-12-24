---
title: "Databases: keys and joins"
lang: "en"
---

# The relational model

A relational database stores data in tables. Each row describes an object, each column a property.

**Primary key**: attribute, or set of attributes, that identifies each row uniquely.

**Foreign key**: attribute that refers to the primary key of another table.

## Example

| Table | Primary key | Rows |
|:------|:-----------:|-----:|
| Student | `student_id` | 120 |
| Grade | `grade_id` | 840 |

## How many rows?

The product of two tables of $n$ and $m$ rows has $n \times m$ rows. The average grade is:

$$
\bar{x} = \frac{1}{n} \sum_{i=1}^{n} x_i
$$

# Joins

A join brings together the rows of two tables that share the same value.

1. Choose the tables to connect.
2. Write the join condition.
3. Keep only the useful columns.

```sql
SELECT s.name, g.value
FROM student s JOIN grade g ON g.student_id = s.student_id;
```

::: note
Without a join condition, you get every possible combination.
:::

::: retenir
**Key points**

- A primary key is unique and never empty.
- A foreign key connects two tables.
- A join always needs a condition.
:::
