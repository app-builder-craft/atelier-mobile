require 'base64'
require 'digest'
require 'fileutils'
require 'json'
require 'open3'
require 'tmpdir'
require 'yaml'

reel, vraie, amont, projet, depart, applique = ARGV

def git(repertoire, *arguments)
  sortie, statut = Open3.capture2e('git', '-C', repertoire, *arguments)
  raise sortie unless statut.success?
  sortie
end

def arbre(repertoire, revision, prefixe = '')
  tree = git(repertoire, 'ls-tree', '-rz', revision).split("\0").map do |entree|
    metadonnees, chemin = entree.split("\t", 2)
    mode, type, sha = metadonnees.split
    { path: prefixe + chemin, mode: mode, type: type, sha: sha }
  end
  { truncated: false, tree: tree }
end

def workflow(nom)
  YAML.safe_load(File.read(File.join(ARGV.first, "coque/.github/workflows/#{nom}.yml")))
end

def jouer(script, env, message = nil, dossier: env.fetch('RUNNER_TEMP'))
  sortie, statut = Open3.capture2e(env, 'bash', '-eo', 'pipefail', '-c', script, chdir: dossier)
  sortie.force_encoding(Encoding::UTF_8)
  return if message ? !statut.success? && sortie.include?(message) : statut.success?
  raise "Résultat inattendu (#{message || 'succès attendu'}) : #{sortie}"
end

Dir.mktmpdir do |travail|
  env = {
    'PATH' => "#{travail}:#{ENV.fetch('PATH')}", 'RUNNER_TEMP' => travail,
    'GITHUB_EVENT_PATH' => "#{travail}/evenement.json", 'GH_REPONSES' => "#{travail}/reponses.json",
    'GITHUB_REPOSITORY' => 'exemple/application', 'GH_REPO' => 'exemple/application',
    'GITHUB_STEP_SUMMARY' => "#{travail}/resume", 'TITRE' => 'Une mise à jour de l’atelier est prête',
  }
  File.write(env.fetch('GITHUB_EVENT_PATH'), JSON.generate(number: 1, pull_request: { head: { sha: 'tete' } }))
  File.write("#{travail}/gh", <<~'RUBY')
    #!/usr/bin/env ruby
    require 'json'
    if ARGV[0] == 'issue'
      File.open(File.join(ENV.fetch('RUNNER_TEMP'), 'issues'), 'a') { |f| f.puts ARGV.drop(1).join(' ') }
    else
      abort "Appel inattendu : #{ARGV.inspect}" unless ARGV.shift == 'api'
      reponses = JSON.parse(File.read(ENV.fetch('GH_REPONSES')))
      route = ARGV.find { |a| a.start_with?('repos/') }
      reponse = reponses.fetch(route)
      puts reponse.is_a?(String) ? reponse : JSON.generate(reponse)
    end
  RUBY
  File.chmod(0o755, "#{travail}/gh")
  depot = 'repos/exemple/application'
  atelier = 'repos/app-builder-craft/atelier-mobile'
  fabrique = lambda do |source, ancienne, nouvelle, base, fusion|
    {
      "#{depot}/pulls/1" => { state: 'open', mergeable: true, base: { sha: 'base' }, head: { sha: 'tete' }, merge_commit_sha: 'fusion' },
      "#{depot}/git/commits/fusion" => { parents: [{ sha: 'base' }, { sha: 'tete' }] },
      "#{depot}/git/trees/base?recursive=1" => base,
      "#{depot}/git/trees/fusion?recursive=1" => fusion,
      "#{atelier}/commits?sha=refs%2Fheads%2Fmain&per_page=100" => [ancienne, nouvelle].uniq.join("\n"),
      "#{atelier}/compare/#{ancienne}...#{nouvelle}?per_page=1" => { status: 'ahead' },
      "#{atelier}/contents/proprietaires?ref=#{nouvelle}" => { content: Base64.strict_encode64(git(source, 'show', "#{nouvelle}:proprietaires")) },
      "#{atelier}/git/trees/#{nouvelle}?recursive=1" => arbre(source, "#{nouvelle}:coque", 'coque/'),
    }
  end
  garde = workflow('garde')
  raise 'La garde doit utiliser la base de la PR, avec les seuls droits de lecture' unless
    garde.fetch(true).key?('pull_request_target') && garde.fetch('permissions').values.all? { |p| p == 'read' }
  etape = garde.dig('jobs', 'garde', 'steps').fetch(0)
  raise 'La garde ne doit rien extraire de la PR' unless garde.dig('jobs', 'garde', 'steps') == [etape] && !etape['uses']
  script = etape.fetch('run')
  controler = lambda do |reponses, prefixe, message = nil|
    File.write(env.fetch('GH_REPONSES'), JSON.generate(reponses))
    jouer(script, env.merge('MOBILE' => prefixe), message)
  end

  revision = git(reel, 'rev-parse', 'HEAD').strip
  %w[mobile/ seul].each do |contexte|
    prefixe = contexte == 'seul' ? '' : contexte
    base = arbre(vraie, 'HEAD:Mobile', prefixe)
    fichiers = base.fetch(:tree)
    remplacer = ->(nom, **champs) do
      fichiers.map { |f| f[:path] == prefixe + nom ? f.merge(champs) : f }
    end
    tester = lambda do |tree, message = nil, truncated: false|
      controler.call(fabrique.call(reel, revision, revision, base, { tree: tree, truncated: truncated }), prefixe, message)
    end
    tester.call(fichiers + [{ path: prefixe + 'interface/src/main/java/atelier/mobile/interfaceui/Ecran.kt', mode: '100644', type: 'blob', sha: 'ecran' }])
    partages = %w[gradle/libs.versions.toml interface/build.gradle.kts interface/gradle.lockfile gradle/verification-metadata.xml]
    tester.call(fichiers.map do |fichier|
      partages.include?(fichier[:path].delete_prefix(prefixe)) ? fichier.merge(sha: 'bibliotheque-ajoutee') : fichier
    end)
    tester.call(remplacer.call('verifier', sha: Digest::SHA1.hexdigest("blob 0\0")), prefixe + 'verifier')
    tester.call(remplacer.call('gradle/wrapper/gradle-wrapper.properties', sha: 'autre'), prefixe + 'gradle/wrapper/gradle-wrapper.properties')
    tester.call(remplacer.call('.atelier-revision', sha: 'invention'), "#{prefixe}.atelier-revision : restaurez la révision")
    tester.call(fichiers.reject { |f| f[:path] == prefixe + 'verifier' }, prefixe + 'verifier')
    tester.call(remplacer.call('verifier', mode: '100644'), prefixe + 'verifier')
    tester.call(fichiers + [{ path: prefixe + 'gradle/fichier-en-trop', mode: '100644', type: 'blob', sha: 'en-trop' }], %Q("#{prefixe}gradle/fichier-en-trop" : retirez le fichier))
    tester.call(fichiers, 'incomplet', truncated: true)
  end

  origine = git(amont, 'rev-parse', 'HEAD^').strip
  cible = git(amont, 'rev-parse', 'HEAD').strip
  avant = arbre(projet, "#{depart}:Appli Android", 'mobile/')
  apres = arbre(projet, "#{applique}:Appli Android", 'mobile/')
  controler.call(fabrique.call(amont, origine, cible, avant, apres), 'mobile/')
  retour = fabrique.call(amont, cible, origine, apres, avant)
  retour["#{atelier}/compare/#{cible}...#{origine}?per_page=1"] = { status: 'behind' }
  controler.call(retour, 'mobile/', 'mobile/.atelier-revision')

  _, comparer, prevenir = workflow('versions-atelier').dig('jobs', 'versions', 'steps')
  dossier = File.join(vraie, 'Mobile')
  moteur = File.read(File.join(dossier, 'gradle/libs.versions.toml'))[/^atelier = "([^"]+)"/, 1]
  rapport = "#{travail}/versions.md"
  issues = "#{travail}/issues"
  essais = [
    ['v999.0.0', '', '', 'create'],
    ['v999.0.0', '42', "À jour côté web\n", 'edit 42'],
    ["v#{moteur}", '42', "Écarts côté web\n", 'edit 42'],
    ["v#{moteur}", '42', "À jour côté web\n", 'close 42'],
    ["v#{moteur}", '', '', nil],
  ]
  essais.each do |tag, numero, web, commande|
    FileUtils.rm_f(issues)
    File.write(rapport, web)
    File.write(env.fetch('GH_REPONSES'), JSON.generate(
      "#{atelier}/releases/latest" => tag, "#{depot}/issues?state=open&per_page=100" => numero
    ))
    jouer(comparer.fetch('run'), env, dossier: dossier)
    jouer(prevenir.fetch('run'), env)
    raise "Issue attendue : #{commande.inspect}" unless commande ? File.read(issues).start_with?(commande) : !File.exist?(issues)
    texte = File.read(rapport)
    raise 'La veille a perdu le rapport web' unless texte.include?(web)
    if tag != "v#{moteur}"
      raise 'Commande de mise à jour manquante' unless texte.include?("./actualiser-atelier #{tag.delete_prefix('v')}")
    end
  end

  fichier = File.join(reel, '.github/workflows/verify.yml')
  sabotage = File.read(fichier).sub(/^.*run: \.\/essais\/evolution\/verifier\n/, '')
  sortie = File.join(travail, 'verify.yml')
  File.write(sortie, sabotage)
  resultat, statut = Open3.capture2e('ruby', 'essais/moteur/ci.rb', sortie, chdir: reel)
  raise resultat unless !statut.success? && resultat.include?('Essais sans appel dans verify.yml : essais/evolution/verifier')

  FileUtils.cp_r(File.join(reel, 'essais'), travail)
  relais = 'essais/evolution/relais'
  File.write(File.join(travail, relais), "exec ./essais/evolution/verifier\n")
  File.write(sortie, File.read(fichier).sub('./essais/evolution/verifier', "./#{relais}"))
  jouer('ruby essais/moteur/ci.rb verify.yml', env)
  File.write(File.join(travail, relais), "# exec ./essais/evolution/verifier\n")
  jouer('ruby essais/moteur/ci.rb verify.yml', env, 'Essais sans appel dans verify.yml : essais/evolution/verifier')
end

puts 'Garde mobile, suivi de version et appel des essais vérifiés.'
