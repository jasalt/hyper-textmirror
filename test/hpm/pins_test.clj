(ns hpm.pins-test
  (:require [clojure.test :refer [deftest is]]
            [clojure.edn :as edn]
            [cheshire.core :as json]
            [pm.schema.basic :as basic]))

(deftest browser-and-native-port-pins-match
  (let [ported (edn/read-string (slurp "../prosemirror-clj/PORTED.edn"))
        deps (:dependencies (json/parse-string (slurp "client/package.json") true))]
    (doseq [pkg ["prosemirror-model" "prosemirror-transform" "prosemirror-schema-basic" "prosemirror-schema-list"]]
      (is (= (get-in ported [:packages (symbol pkg) :version]) (get deps (keyword pkg))) pkg))))

(deftest browser-and-native-schema-spec-match
  (is (= basic/spec (json/parse-string (slurp "client/schema-spec.json") true))
      "Regenerate with cd client && npm run schema-spec when changing the JS schema"))
