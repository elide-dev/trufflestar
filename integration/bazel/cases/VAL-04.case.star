# bazel value ["One_two3three", "One_Two3Three", "", "", "Éa", "éA", "Éa", "Éa"]
s = "oNE_tWo3THREE"
title = s.title
capture([s.capitalize(), title(), "".title(), "".capitalize(), "ÉA".lower(), "éa".upper(), "éA".capitalize(), "éA".title()])
