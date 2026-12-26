# Where LarkBoard is offered, and why

Checked December 26, 2026, from the rules themselves. A record of our reasoning, not legal advice.

**Offered:** United States, Canada; and all of Latin America that Play lists, except Cuba:
Argentina, Belize, Bolivia, Brazil, Chile, Colombia, Costa Rica, Dominican Republic, Ecuador, El Salvador, Guatemala,
Haiti, Honduras, Mexico, Nicaragua, Panama, Paraguay, Peru, Uruguay, Venezuela. (Puerto Rico is part of the United States on Play.)

## US export rules

- **Encryption.** LarkBoard only uses standard cryptography: HTTPS through Android, and AES-256-GCM (androidx.security) for its own
  settings. Its source is public. 15 CFR 742.15(b) asks for a notice only for *non-standard* cryptography; publicly available
  source, and the matching object code (734.7(b)), is not subject to the EAR. The self-classification report in 740.17(e)(3)
  covers components, "executable software" and non-mass-market items, not a finished consumer app. So: nothing to file.
  Look again if LarkBoard ever ships its own cryptography or stops being open source.
- **Cuba: left out.** The embargo (31 CFR part 515) stays, and was tightened on September 30, 2026 (91 FR 61748). 515.578(a) still
  allows some free internet services, but whether it covers a keyboard's text cleanup is unclear, with a separate rule for software
  and barred government users. Not worth it for a free app.
- **Venezuela and Nicaragua: allowed.** US sanctions there target governments and named people, not the public. LarkBoard has no
  payments and no accounts. If it ever takes payments, check again.

## Brazil: offered, with one open question

Decided December 26, 2026: launch, accepting the risk below.

- **Digital ECA** (Lei 15.211/2025, in force since March 17, 2026; general enforcement expected from January 2027). It covers products
  "de acesso provável" by minors: likely and appealing to them, easy to get, *and* a significant risk to their privacy or development.
  Not aimed at children, no social features, no ads: we think LarkBoard falls outside, but the text doesn't settle it for a
  keyboard. If it falls inside, article 40 wants a legal representative in Brazil. Worth asking a Brazilian lawyer.
  Penalties (article 35): a warning with up to 30 days to fix it; fines of up to 10% of the group's revenue in Brazil or, without
  revenue there, R$10 to R$1,000 per registered user, at most R$50 million; suspension or a ban, by a court. LarkBoard has no
  revenue in Brazil and no registered users. If the ANPD writes to us, answer at once.
- **LGPD.** The privacy policy is in Portuguese, names the contact, the rights of article 18, and that the server is in the US.
